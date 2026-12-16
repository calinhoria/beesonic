package speaker

import (
	"context"
	"testing"
	"time"
)

func TestLinkPlayDiscovery(t *testing.T) {
	for st, want := range map[string]bool{queueService: true, "urn:schemas-upnp-org:device:MediaRenderer:1": false, "": false} {
		packet := []byte("HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.7:49152/description.xml\r\nST: " + st + "\r\n\r\n")
		if isLinkPlayReply(packet) != want {
			t.Errorf("unexpected result for %q", st)
		}
	}
	if _, _, ok := identify([]byte(`{"DeviceName":"TV"}`)); ok {
		t.Fatal("missing UUID accepted")
	}
}

func TestLinkPlayDHCPChange(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	devices := linkDevices{}
	registrations := 0
	register := func(child context.Context, id, name string, d *linkPlay) <-chan struct{} {
		registrations++
		return child.Done()
	}
	for _, addr := range []string{"192.168.1.7", "192.168.1.7", "192.168.1.42"} {
		id, name, ok := identify([]byte(`{"uuid":"stable-test-uuid","DeviceName":"Office","project":"AudioPro_C5I","apcli0":"` + addr + `"}`))
		if !ok {
			t.Fatal("valid response rejected")
		}
		devices.observe(ctx, register, id, name, addr, time.Now())
		if devices[id].device.addr != addr {
			t.Fatal("stale address")
		}
	}
	if registrations != 1 || len(devices) != 1 {
		t.Fatal("duplicated output after address change")
	}
	id, name, _ := identify([]byte(`{"uuid":"second-uuid","DeviceName":"Office","project":"AudioPro_C5I"}`))
	devices.observe(ctx, register, id, name, "192.168.1.8", time.Now())
	if len(devices) != 2 {
		t.Fatal("speakers with matching names merged")
	}
}
