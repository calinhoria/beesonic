package speaker

import (
	"bufio"
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"log"
	"net"
	"net/http"
	"strings"
	"time"
)

// LinkPlay advertises its vendor-specific queue service over SSDP. Generic
// MediaRenderer devices (TVs, DLNA apps) need not implement its HTTP API.
const queueService = "urn:schemas-wiimu-com:service:PlayQueue:1"

func isLinkPlayReply(packet []byte) bool {
	r, err := http.ReadResponse(bufio.NewReader(bytes.NewReader(packet)), nil)
	if err != nil {
		return false
	}
	defer r.Body.Close()
	return r.StatusCode == 200 && strings.EqualFold(r.Header.Get("ST"), queueService)
}

func candidates(ctx context.Context, manual string) map[string]bool {
	addresses := map[string]bool{}
	if ip := net.ParseIP(manual); ip.IsPrivate() && ip.To4() != nil {
		addresses[ip.String()] = true
	}
	socket, err := net.ListenUDP("udp4", nil)
	if err != nil {
		return addresses
	}
	defer socket.Close()
	stop := context.AfterFunc(ctx, func() { socket.Close() })
	defer stop()
	target := &net.UDPAddr{IP: net.IPv4(239, 255, 255, 250), Port: 1900}
	query := "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: " + queueService + "\r\n\r\n"
	if _, err = socket.WriteToUDP([]byte(query), target); err != nil {
		return addresses
	}
	socket.SetReadDeadline(time.Now().Add(2 * time.Second))
	buf := make([]byte, 8192)
	for len(addresses) < 64 {
		n, src, err := socket.ReadFromUDP(buf)
		if err != nil {
			break
		}
		// Never follow a LOCATION URL supplied by a multicast peer.
		if src.IP.IsPrivate() && isLinkPlayReply(buf[:n]) {
			addresses[src.IP.String()] = true
		}
	}
	return addresses
}

type linkInfo struct{ UUID, DeviceName, Project string }

func identify(b []byte) (string, string, bool) {
	var info linkInfo
	if json.Unmarshal(b, &info) != nil || strings.TrimSpace(info.UUID) == "" || info.Project == "" {
		return "", "", false
	}
	if info.DeviceName == "" {
		info.DeviceName = info.Project
	}
	sum := sha256.Sum256([]byte(strings.ToLower(strings.TrimSpace(info.UUID))))
	return fmt.Sprintf("%x", sum[:16]), info.DeviceName, true
}

type registerOutput func(context.Context, string, string, *linkPlay) <-chan struct{}
type discovered struct {
	device *linkPlay
	seen   time.Time
	cancel context.CancelFunc
	done   <-chan struct{}
}
type linkDevices map[string]*discovered

func (devices linkDevices) observe(ctx context.Context, register registerOutput, id, name, addr string, now time.Time) {
	old := devices[id]
	if old != nil {
		select {
		case <-old.done:
			old.cancel()
		default:
			old.seen = now
			old.device.mu.Lock()
			if old.device.addr != addr {
				log.Printf("LinkPlay address changed: %q at %s", name, addr)
				old.device.addr = addr
			}
			old.device.mu.Unlock()
			if old.device.rediscovered != nil {
				old.device.rediscovered()
			}
			return
		}
	}
	child, cancel := context.WithCancel(ctx)
	d := &linkPlay{addr: addr}
	devices[id] = &discovered{device: d, seen: now, cancel: cancel, done: register(child, id, name, d)}
	log.Printf("LinkPlay discovered: %q at %s", name, addr)
}

func discoverLinkPlay(ctx context.Context, manual string, register registerOutput) {
	devices := linkDevices{}
	for ctx.Err() == nil {
		for addr := range candidates(ctx, manual) {
			if ctx.Err() != nil {
				return
			}
			probe := &linkPlay{addr: addr}
			b, err := probe.request("getStatusEx")
			if err != nil {
				continue
			}
			if id, name, ok := identify(b); ok {
				devices.observe(ctx, register, id, name, addr, time.Now())
			}
		}
		for id, d := range devices {
			if time.Since(d.seen) > 3*time.Minute {
				// Some Wi-Fi networks drop multicast intermittently. Confirm once
				// by unicast before retiring an otherwise healthy output.
				b, err := d.device.request("getStatusEx")
				if got, _, ok := identify(b); err == nil && ok && got == id {
					d.seen = time.Now()
					if d.device.rediscovered != nil {
						d.device.rediscovered()
					}
					continue
				}
				if d.device.selected != nil && d.device.selected() {
					continue
				}
				d.cancel()
				delete(devices, id)
			}
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(28 * time.Second):
		}
	}
}
