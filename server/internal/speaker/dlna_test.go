package speaker

import (
	"beesonic/internal/api"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
)

// fakeRenderer answers AVTransport and RenderingControl the way a TV does, and records the actions it was sent.
type fakeRenderer struct {
	mu      sync.Mutex
	state   string
	rel     string
	total   string
	volume  string
	actions []string
	uri     string
	meta    string
}

func (f *fakeRenderer) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	b, _ := io.ReadAll(r.Body)
	action := strings.Trim(r.Header.Get("SOAPACTION"), `"`)
	action = action[strings.Index(action, "#")+1:]
	f.mu.Lock()
	defer f.mu.Unlock()
	f.actions = append(f.actions, action)
	args := elements(b)
	reply := ""
	switch action {
	case "SetAVTransportURI":
		f.uri, f.meta = args["CurrentURI"], args["CurrentURIMetaData"]
		if !strings.Contains(args["CurrentURIMetaData"], `protocolInfo="http-get:*:audio/flac:DLNA.ORG_OP=01;`) {
			w.WriteHeader(500)
			io.WriteString(w, "<errorCode>714</errorCode>")
			return
		}
	case "Play":
		f.state = "PLAYING"
	case "Pause":
		f.state = "PAUSED_PLAYBACK"
	case "Stop":
		f.state = "STOPPED"
	case "Seek":
		f.rel = args["Target"]
	case "SetVolume":
		f.volume = args["DesiredVolume"]
	case "GetTransportInfo":
		reply = "<CurrentTransportState>" + f.state + "</CurrentTransportState>"
	case "GetPositionInfo":
		reply = "<RelTime>" + f.rel + "</RelTime><TrackDuration>" + f.total + "</TrackDuration>"
	case "GetVolume":
		reply = "<CurrentVolume>" + f.volume + "</CurrentVolume>"
	}
	io.WriteString(w, `<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:`+action+`Response>`+reply+`</u:`+action+`Response></s:Body></s:Envelope>`)
}

func (f *fakeRenderer) set(state, rel string) {
	f.mu.Lock()
	f.state, f.rel = state, rel
	f.mu.Unlock()
}

func TestDLNAPlayback(t *testing.T) {
	f := &fakeRenderer{state: "NO_MEDIA_PRESENT", rel: "0:00:00", total: "0:03:20", volume: "30"}
	srv := httptest.NewServer(f)
	defer srv.Close()
	d := &dlna{transport: srv.URL + "/av", rendering: srv.URL + "/rc"}

	if err := d.load(api.OutputTrack{URL: "http://192.168.1.90:5082/speaker/x", Mime: "audio/flac", Cover: "http://192.168.1.90:5082/speaker/c.jpg", Title: "Song & co", Artist: "Artist", Album: "LP"}, 65000); err != nil {
		t.Fatal(err)
	}
	if f.uri != "http://192.168.1.90:5082/speaker/x" || !strings.Contains(f.meta, "<dc:creator>Artist</dc:creator>") || !strings.Contains(f.meta, "<dc:title>Song &amp; co</dc:title><dc:creator>Artist</dc:creator><upnp:artist>Artist</upnp:artist>") || !strings.Contains(f.meta, "<upnp:albumArtURI>http://192.168.1.90:5082/speaker/c.jpg</upnp:albumArtURI>") {
		t.Fatalf("uri %q meta %q", f.uri, f.meta)
	}
	// A song change while playing goes straight to the new song: a Stop makes a TV show its last input meanwhile.
	f.set("PLAYING", "0:00:10")
	if err := d.load(api.OutputTrack{URL: "http://192.168.1.90:5082/speaker/y", Mime: "audio/flac", Title: "Next"}, 65000); err != nil {
		t.Fatal(err)
	}
	for _, a := range f.actions {
		if a == "Stop" {
			t.Fatalf("a song change stopped the renderer: %v", f.actions)
		}
	}
	// Playing: the position it was asked to start from is sought once.
	s, err := d.poll()
	if err != nil || !s.waiting || f.rel != "0:01:05" {
		t.Fatalf("start %+v %v rel %s", s, err, f.rel)
	}
	f.set("PLAYING", "0:01:10")
	if s, err = d.poll(); err != nil || s.pos != 70000 || s.vol != 30 || s.paused || s.finished {
		t.Fatalf("playing %+v %v", s, err)
	}
	if err = d.control("volume", 55); err != nil || f.volume != "55" {
		t.Fatalf("volume %v %s", err, f.volume)
	}
	if err = d.control("pause", 0); err != nil {
		t.Fatal(err)
	}
	if s, _ = d.poll(); !s.paused {
		t.Fatalf("paused %+v", s)
	}
	// Stopped far from the end: somebody stopped it on the TV.
	f.set("PLAYING", "0:01:20")
	d.poll()
	f.set("STOPPED", "0:00:00")
	if _, err = d.poll(); err == nil {
		t.Fatal("a stop in the middle was taken for the end")
	}
	// Near the end, a stop is the end of the song.
	f.set("PLAYING", "0:03:18")
	d.poll()
	f.set("STOPPED", "0:00:00")
	if s, err = d.poll(); err != nil || !s.finished {
		t.Fatalf("end %+v %v", s, err)
	}
}

func TestDLNADiscovery(t *testing.T) {
	got := pickRenderers(map[string][]rendererReply{
		"192.168.1.17":  {{location: "http://192.168.1.17:38400/MediaServer/rendererdevicedesc.xml", server: "Platform 1.0 His/1.0 UPnP/1.0", st: rendererType}},
		"192.168.1.7":   {{location: "http://192.168.1.7:49152/description.xml", st: rendererType}, {st: queueService}},
		"192.168.1.128": {{location: "http://192.168.1.128:33189/desc", st: rendererType}, {server: "Android/14 UPnP/1.1 beesonic/1.0", st: "urn:dial-multiscreen-org:service:dial:1"}},
		"192.168.1.30":  {{location: "http://10.0.0.1/desc.xml", st: rendererType}}, // points elsewhere: not followed
		"192.168.1.160": {{location: "http://192.168.1.160:5200/Printer.xml", st: "upnp:rootdevice"}},
	})
	if len(got) != 2 || got["192.168.1.17"] == "" || got["192.168.1.7"] == "" {
		t.Fatalf("renderers %v", got)
	}
	info, err := parseDescription("http://192.168.1.17:38400/MediaServer/rendererdevicedesc.xml", []byte(`<root><device><friendlyName>Smart TV</friendlyName><UDN>uuid:b24ad1e8</UDN><serviceList>
<service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>/upnp/control/AVTransport1</controlURL></service>
<service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType><controlURL>http://10.0.0.1/rc</controlURL></service>
</serviceList></device></root>`))
	if err != nil || info.name != "Smart TV" || info.transport != "http://192.168.1.17:38400/upnp/control/AVTransport1" || info.rendering != "" || info.id == "" {
		t.Fatalf("description %+v %v", info, err)
	}
	if parseClock("0:03:20.500") != 200500 || parseClock("NOT_IMPLEMENTED") != 0 || clock(3725000) != "1:02:05" {
		t.Fatal("clock")
	}
}
