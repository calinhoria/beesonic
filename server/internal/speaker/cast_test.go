package speaker

import (
	"encoding/binary"
	"encoding/json"
	"io"
	"net"
	"testing"
	"time"

	"github.com/gogo/protobuf/proto"
	pb "github.com/vishen/go-chromecast/cast/proto"
)

func TestCastEndDuringStatusRequest(t *testing.T) {
	client, device := net.Pipe()
	defer client.Close()
	defer device.Close()
	device.SetDeadline(time.Now().Add(2 * time.Second))
	c := cast{conn: client, session: 42, transport: "app"}
	done := make(chan error, 1)
	go func() {
		s, err := c.poll()
		if !s.finished && err == nil {
			t.Error("missed end of track")
		}
		done <- err
	}()
	var n uint32
	if err := binary.Read(device, binary.BigEndian, &n); err != nil {
		t.Fatal(err)
	}
	buf := make([]byte, n)
	if _, err := io.ReadFull(device, buf); err != nil {
		t.Fatal(err)
	}
	var m pb.CastMessage
	if err := proto.Unmarshal(buf, &m); err != nil {
		t.Fatal(err)
	}
	var req reply
	if err := json.Unmarshal([]byte(m.GetPayloadUtf8()), &req); err != nil || req.Type != "GET_STATUS" {
		t.Fatal("expected status request")
	}
	for _, msg := range []string{
		`{"type":"MEDIA_STATUS","status":[{"mediaSessionId":42,"idleReason":"FINISHED"}]}`,
		`{"type":"RECEIVER_STATUS","requestId":1,"status":{"applications":[{"appId":"CC1AD845","transportId":"app"}]}}`,
	} {
		m.PayloadUtf8 = &msg
		b, err := proto.Marshal(&m)
		if err != nil {
			t.Fatal(err)
		}
		if _, err = device.Write(append(binary.BigEndian.AppendUint32(nil, uint32(len(b))), b...)); err != nil {
			t.Fatal(err)
		}
	}
	if err := <-done; err != nil {
		t.Fatal(err)
	}
}
