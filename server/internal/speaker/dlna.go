package speaker

// A generic UPnP/DLNA MediaRenderer (a Hisense VIDAA TV, other smart TVs, DLNA apps): the server sends it each track's
// URL through the standard AVTransport and RenderingControl services and reads back where it is.

import (
	"beesonic/internal/api"
	"bufio"
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/xml"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	rendererType  = "urn:schemas-upnp-org:device:MediaRenderer:1"
	avTransport   = "urn:schemas-upnp-org:service:AVTransport:1"
	renderControl = "urn:schemas-upnp-org:service:RenderingControl:1"
)

type dlna struct {
	rediscovered func()
	mu           sync.RWMutex
	transport    string // control URLs
	rendering    string
	started      bool
	pending      int64
	left         int64
	stopping     time.Time
}

// One connection per request, closed after it. Birou advertises keep-alive
// but drops the connection after a SetAVTransportURI with a cover, so a Play
// sent on it fails with EOF.
var dlnaHTTP = &http.Client{Timeout: localHTTP.Timeout, CheckRedirect: localHTTP.CheckRedirect, Transport: &http.Transport{DisableKeepAlives: true}}

func (d *dlna) urls() (string, string) {
	d.mu.RLock()
	defer d.mu.RUnlock()
	return d.transport, d.rendering
}

// soap calls an action and returns the reply's elements by name.
func soap(control, service, action string, args [][2]string) (map[string]string, error) {
	var b strings.Builder
	b.WriteString(`<?xml version="1.0" encoding="utf-8"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:`)
	b.WriteString(action + ` xmlns:u="` + service + `">`)
	for _, a := range args {
		b.WriteString("<" + a[0] + ">")
		_ = xml.EscapeText(&b, []byte(a[1]))
		b.WriteString("</" + a[0] + ">")
	}
	b.WriteString(`</u:` + action + `></s:Body></s:Envelope>`)
	req, err := http.NewRequest("POST", control, strings.NewReader(b.String()))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", `text/xml; charset="utf-8"`)
	req.Header.Set("SOAPACTION", `"`+service+`#`+action+`"`)
	r, err := dlnaHTTP.Do(req)
	if err != nil {
		return nil, fmt.Errorf("renderer unavailable during %s: %w", action, err)
	}
	defer r.Body.Close()
	body, err := io.ReadAll(io.LimitReader(r.Body, 1<<20))
	if err != nil {
		return nil, err
	}
	out := elements(body)
	if r.StatusCode != 200 {
		return out, fmt.Errorf("renderer refused %s (%s %s)", action, out["errorCode"], out["errorDescription"])
	}
	return out, nil
}

// elements maps each leaf element's local name to its text.
func elements(b []byte) map[string]string {
	out := map[string]string{}
	dec := xml.NewDecoder(bytes.NewReader(b))
	var name string
	var text strings.Builder
	for {
		t, err := dec.Token()
		if err != nil {
			return out
		}
		switch t := t.(type) {
		case xml.StartElement:
			name = t.Name.Local
			text.Reset()
		case xml.CharData:
			text.Write(t)
		case xml.EndElement:
			if name == t.Name.Local {
				if _, ok := out[name]; !ok {
					out[name] = strings.TrimSpace(text.String())
				}
			}
			name = ""
		}
	}
}

func clock(ms int64) string {
	s := max(ms, 0) / 1000
	return fmt.Sprintf("%d:%02d:%02d", s/3600, s/60%60, s%60)
}

// parseClock reads H:MM:SS(.fff); anything else (NOT_IMPLEMENTED) is 0.
func parseClock(s string) int64 {
	parts := strings.Split(strings.TrimSpace(s), ":")
	if len(parts) != 3 {
		return 0
	}
	h, e1 := strconv.ParseInt(parts[0], 10, 64)
	m, e2 := strconv.ParseInt(parts[1], 10, 64)
	sec, e3 := strconv.ParseFloat(parts[2], 64)
	if e1 != nil || e2 != nil || e3 != nil {
		return 0
	}
	return (h*3600+m*60)*1000 + int64(sec*1000)
}

// dlnaFlags: streamed, seekable by byte range (DLNA.ORG_OP=01), background transfer. Strict renderers (TVs) read the
// metadata, the cover above all, only when the item is described the DLNA way.
const dlnaFlags = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"

func didl(t api.OutputTrack) string {
	var b bytes.Buffer
	esc := func(s string) string { b.Reset(); _ = xml.EscapeText(&b, []byte(s)); return b.String() }
	pn := ""
	if t.Mime == "audio/mpeg" {
		pn = "DLNA.ORG_PN=MP3;"
	}
	res := `<res protocolInfo="http-get:*:` + esc(t.Mime) + `:` + pn + dlnaFlags + `"`
	if t.Seconds > 0 {
		res += ` duration="` + clock(int64(t.Seconds)*1000) + `.000"`
	}
	if t.Size > 0 {
		res += ` size="` + strconv.FormatInt(t.Size, 10) + `"`
	}
	return `<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" xmlns:dlna="urn:schemas-dlna-org:metadata-1-0/">` +
		// Plain tags, no attributes: a Hisense reads the artist and cover only from a bare <upnp:artist> and
		// <upnp:albumArtURI> (it showed "unknown" for an artist with role="Performer").
		`<item id="0" parentID="-1" restricted="1"><dc:title>` + esc(t.Title) + `</dc:title><dc:creator>` + esc(t.Artist) + `</dc:creator>` +
		`<upnp:artist>` + esc(t.Artist) + `</upnp:artist><upnp:album>` + esc(t.Album) + `</upnp:album>` +
		`<upnp:albumArtURI>` + esc(t.Cover) + `</upnp:albumArtURI>` +
		`<upnp:class>object.item.audioItem.musicTrack</upnp:class>` + res + `>` + esc(t.URL) + `</res></item></DIDL-Lite>`
}

func (d *dlna) transportCall(action string, args ...[2]string) (map[string]string, error) {
	t, _ := d.urls()
	return soap(t, avTransport, action, append([][2]string{{"InstanceID", "0"}}, args...))
}

func (d *dlna) load(t api.OutputTrack, pos int64) error {
	d.started, d.pending, d.left = false, pos, 0
	// The new song replaces the playing one directly: a Stop first makes a TV close its player and show its last
	// input (cable TV) until the song starts. Only a renderer that refuses a new song while it plays is stopped first.
	set := func() error {
		_, err := d.transportCall("SetAVTransportURI", [2]string{"CurrentURI", t.URL}, [2]string{"CurrentURIMetaData", didl(t)})
		return err
	}
	if err := set(); err != nil {
		if lostConnection(err) {
			return err
		}
		_, _ = d.transportCall("Stop")
		if err = set(); err != nil {
			return err
		}
	}
	_, err := d.transportCall("Play", [2]string{"Speed", "1"})
	return err
}

func (d *dlna) control(cmd string, n int64) error {
	switch cmd {
	case "seek":
		_, err := d.transportCall("Seek", [2]string{"Unit", "REL_TIME"}, [2]string{"Target", clock(n)})
		return err
	case "volume":
		_, r := d.urls()
		if r == "" {
			return nil
		}
		_, err := soap(r, renderControl, "SetVolume", [][2]string{{"InstanceID", "0"}, {"Channel", "Master"}, {"DesiredVolume", strconv.FormatInt(n, 10)}})
		return err
	case "play":
		_, err := d.transportCall("Play", [2]string{"Speed", "1"})
		return err
	case "pause":
		_, err := d.transportCall("Pause")
		return err
	case "stop":
		_, err := d.transportCall("Stop")
		return err
	}
	return nil
}

func (d *dlna) poll() (status, error) {
	info, err := d.transportCall("GetTransportInfo")
	if err != nil {
		return status{}, err
	}
	at, err := d.transportCall("GetPositionInfo")
	if err != nil {
		return status{}, err
	}
	s := status{pos: parseClock(at["RelTime"]), vol: -1}
	if _, r := d.urls(); r != "" {
		if v, err := soap(r, renderControl, "GetVolume", [][2]string{{"InstanceID", "0"}, {"Channel", "Master"}}); err == nil {
			if n, err := strconv.Atoi(v["CurrentVolume"]); err == nil {
				s.vol = n
			}
		}
	}
	switch info["CurrentTransportState"] {
	case "PLAYING":
		d.started, d.stopping = true, time.Time{}
		if d.pending >= 1000 {
			n := d.pending
			d.pending = 0
			return status{waiting: true}, d.control("seek", n)
		}
		if total := parseClock(at["TrackDuration"]); total > 0 {
			d.left = max(total-s.pos, 0)
		}
	case "PAUSED_PLAYBACK", "PAUSED_RECORDING":
		s.paused = true
	case "STOPPED", "NO_MEDIA_PRESENT":
		switch {
		case !d.started:
			s.waiting = true
		case d.left <= 3500:
			s.finished = true
		default:
			// Somebody stopped it on the TV, or it lost the stream.
			return s, fmt.Errorf("renderer stopped")
		}
	default: // TRANSITIONING
		s.waiting = true
	}
	return s, nil
}

func (d *dlna) close() {}

// ---- discovery ----

type rendererReply struct {
	location string
	server   string
	st       string
}

// searchRenderers asks every UPnP device on the network what it is, and returns, by address, the MediaRenderers that
// are not a BeeSonic TV (which is a device of its own). A LinkPlay speaker is listed here too, next to its LinkPlay output.
func searchRenderers(ctx context.Context) map[string]string {
	socket, err := net.ListenUDP("udp4", nil)
	if err != nil {
		return nil
	}
	defer socket.Close()
	stop := context.AfterFunc(ctx, func() { socket.Close() })
	defer stop()
	target := &net.UDPAddr{IP: net.IPv4(239, 255, 255, 250), Port: 1900}
	for _, st := range []string{"ssdp:all", rendererType} {
		query := "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: " + st + "\r\n\r\n"
		if _, err = socket.WriteToUDP([]byte(query), target); err != nil {
			return nil
		}
	}
	socket.SetReadDeadline(time.Now().Add(3 * time.Second))
	replies := map[string][]rendererReply{}
	buf := make([]byte, 8192)
	for n := 0; n < 512; n++ {
		size, src, err := socket.ReadFromUDP(buf)
		if err != nil {
			break
		}
		if !src.IP.IsPrivate() || src.IP.To4() == nil {
			continue
		}
		r, err := http.ReadResponse(bufio.NewReader(bytes.NewReader(buf[:size])), nil)
		if err != nil {
			continue
		}
		r.Body.Close()
		ip := src.IP.String()
		replies[ip] = append(replies[ip], rendererReply{r.Header.Get("LOCATION"), r.Header.Get("SERVER"), r.Header.Get("ST")})
	}
	return pickRenderers(replies)
}

func pickRenderers(replies map[string][]rendererReply) map[string]string {
	out := map[string]string{}
	for ip, rs := range replies {
		skip, loc := false, ""
		for _, r := range rs {
			if strings.Contains(strings.ToLower(r.server), "beesonic/") {
				skip = true
			}
			if strings.EqualFold(r.st, rendererType) && loc == "" {
				loc = r.location
			}
		}
		// Only the device's own description is read: a LOCATION pointing anywhere but the sender is not followed.
		if u, err := url.Parse(loc); !skip && err == nil && u.Scheme == "http" && u.Hostname() == ip {
			out[ip] = loc
		}
	}
	return out
}

type rendererInfo struct {
	id, name             string
	transport, rendering string
}

// describe reads a renderer's description: its name, a stable id and its control URLs.
func describe(location string) (rendererInfo, error) {
	r, err := dlnaHTTP.Get(location)
	if err != nil {
		return rendererInfo{}, err
	}
	defer r.Body.Close()
	b, err := io.ReadAll(io.LimitReader(r.Body, 1<<20))
	if err != nil || r.StatusCode != 200 {
		return rendererInfo{}, fmt.Errorf("renderer description unavailable")
	}
	return parseDescription(location, b)
}

func parseDescription(location string, b []byte) (rendererInfo, error) {
	var desc struct {
		URLBase string `xml:"URLBase"`
		Device  struct {
			FriendlyName string `xml:"friendlyName"`
			UDN          string `xml:"UDN"`
			Services     []struct {
				ServiceType string `xml:"serviceType"`
				ControlURL  string `xml:"controlURL"`
			} `xml:"serviceList>service"`
		} `xml:"device"`
	}
	if err := xml.Unmarshal(b, &desc); err != nil {
		return rendererInfo{}, err
	}
	base, err := url.Parse(location)
	if err != nil {
		return rendererInfo{}, err
	}
	if u, err := url.Parse(desc.URLBase); err == nil && desc.URLBase != "" && u.Hostname() == base.Hostname() {
		base = u
	}
	resolve := func(ref string) string {
		u, err := base.Parse(ref)
		// Control stays on the device that described itself.
		if err != nil || u.Hostname() != base.Hostname() || u.Scheme != "http" {
			return ""
		}
		return u.String()
	}
	info := rendererInfo{name: strings.TrimSpace(desc.Device.FriendlyName)}
	for _, s := range desc.Device.Services {
		switch {
		case strings.HasPrefix(s.ServiceType, "urn:schemas-upnp-org:service:AVTransport:"):
			info.transport = resolve(s.ControlURL)
		case strings.HasPrefix(s.ServiceType, "urn:schemas-upnp-org:service:RenderingControl:"):
			info.rendering = resolve(s.ControlURL)
		}
	}
	udn := strings.ToLower(strings.TrimSpace(desc.Device.UDN))
	if udn == "" || info.transport == "" {
		return rendererInfo{}, fmt.Errorf("not a usable renderer")
	}
	sum := sha256.Sum256([]byte(udn))
	info.id = fmt.Sprintf("%x", sum[:16])
	if info.name == "" {
		info.name = "Renderer"
	}
	return info, nil
}

type registerRenderer func(ctx context.Context, id, name string, d *dlna) <-chan struct{}

// discoverDLNA keeps an output for each renderer found, by its UDN, so an address change updates the same output.
func discoverDLNA(ctx context.Context, register registerRenderer) {
	type found struct {
		device   *dlna
		location string
		seen     time.Time
		cancel   context.CancelFunc
		done     <-chan struct{}
	}
	devices := map[string]*found{}
	for ctx.Err() == nil {
		for _, loc := range searchRenderers(ctx) {
			info, err := describe(loc)
			if err != nil {
				continue
			}
			if f := devices[info.id]; f != nil {
				select {
				case <-f.done:
					f.cancel()
					delete(devices, info.id)
				default:
					f.seen, f.location = time.Now(), loc
					f.device.mu.Lock()
					f.device.transport, f.device.rendering = info.transport, info.rendering
					f.device.mu.Unlock()
					if f.device.rediscovered != nil {
						f.device.rediscovered()
					}
					continue
				}
			}
			child, cancel := context.WithCancel(ctx)
			d := &dlna{transport: info.transport, rendering: info.rendering}
			devices[info.id] = &found{device: d, location: loc, seen: time.Now(), cancel: cancel, done: register(child, info.id, info.name, d)}
			log.Printf("DLNA renderer discovered: %q at %s", info.name, loc)
		}
		for id, f := range devices {
			if time.Since(f.seen) > 3*time.Minute {
				// Multicast can drop on Wi-Fi: ask the device itself once before retiring it.
				if info, err := describe(f.location); err == nil && info.id == id {
					f.seen = time.Now()
					if f.device.rediscovered != nil {
						f.device.rediscovered()
					}
					continue
				}
				f.cancel()
				delete(devices, id)
			}
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(30 * time.Second):
		}
	}
}
