package speaker

import (
	"beesonic/internal/api"
	"crypto/tls"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"time"

	"github.com/gogo/protobuf/proto"
	pb "github.com/vishen/go-chromecast/cast/proto"
)

const (
	receiverID   = "receiver-0"
	nsReceiver   = "receiver"
	nsMedia      = "media"
	nsConnection = "tp.connection"
	nsHeartbeat  = "tp.heartbeat"
)

type payload = map[string]any
type cast struct {
	addr             string
	conn             net.Conn
	transport        string
	request, session int
	volume           int
	finished         bool
}
type reply struct {
	Type      string
	RequestID int
	Status    json.RawMessage
}
type mediaState struct {
	MediaSessionID          int
	CurrentTime             float64
	PlayerState, IdleReason string
}

func (c *cast) write(dest, ns string, p payload) error {
	body, err := json.Marshal(p)
	if err != nil {
		return err
	}
	m := pb.CastMessage{ProtocolVersion: pb.CastMessage_CASTV2_1_0.Enum(), PayloadType: pb.CastMessage_STRING.Enum(),
		SourceId: proto.String("sender-0"), DestinationId: &dest, Namespace: proto.String("urn:x-cast:com.google.cast." + ns), PayloadUtf8: proto.String(string(body))}
	b, err := proto.Marshal(&m)
	if err != nil {
		return err
	}
	_, err = c.conn.Write(append(binary.BigEndian.AppendUint32(nil, uint32(len(b))), b...))
	return err
}

// Read unsolicited end events as well as replies to our own commands.
func (c *cast) call(dest, ns string, p payload) (json.RawMessage, error) {
	c.conn.SetDeadline(time.Now().Add(10 * time.Second))
	c.request++
	p["requestId"] = c.request
	if err := c.write(dest, ns, p); err != nil {
		return nil, err
	}
	for {
		var size uint32
		if err := binary.Read(c.conn, binary.BigEndian, &size); err != nil {
			return nil, err
		}
		if size > 1<<20 {
			return nil, fmt.Errorf("oversized Cast response")
		}
		b := make([]byte, size)
		if _, err := io.ReadFull(c.conn, b); err != nil {
			return nil, err
		}
		var m pb.CastMessage
		if err := proto.Unmarshal(b, &m); err != nil {
			return nil, err
		}
		var r reply
		if json.Unmarshal([]byte(m.GetPayloadUtf8()), &r) != nil {
			continue
		}
		if r.Type == "PING" {
			if err := c.write(m.GetSourceId(), nsHeartbeat, payload{"type": "PONG"}); err != nil {
				return nil, err
			}
			continue
		}
		if r.Type == "MEDIA_STATUS" {
			var a []mediaState
			if json.Unmarshal(r.Status, &a) == nil && len(a) > 0 && a[0].MediaSessionID == c.session && a[0].IdleReason == "FINISHED" {
				c.finished = true
			}
		}
		if r.RequestID != c.request {
			continue
		}
		if r.Type != "MEDIA_STATUS" && r.Type != "RECEIVER_STATUS" {
			return nil, fmt.Errorf("Cast response: %s", r.Type)
		}
		return r.Status, nil
	}
}

func (c *cast) receiver(cmd string) error {
	p := payload{"type": cmd}
	if cmd == "LAUNCH" {
		p["appId"] = "CC1AD845"
	}
	b, err := c.call(receiverID, nsReceiver, p)
	if err != nil {
		return err
	}
	var data struct {
		Applications []struct{ AppID, TransportID string }
		Volume       struct{ Level float64 }
	}
	if err = json.Unmarshal(b, &data); err != nil {
		return err
	}
	c.volume = int(data.Volume.Level*100 + .5)
	for _, app := range data.Applications {
		if app.AppID == "CC1AD845" && app.TransportID != "" {
			if c.transport != "" && c.transport != app.TransportID {
				break
			}
			c.transport = app.TransportID
			return nil
		}
	}
	return fmt.Errorf("Cast receiver unavailable")
}
func (c *cast) load(t api.OutputTrack, pos int64) error {
	if c.conn == nil {
		// Cast devices present self-signed certificates on the local network.
		conn, err := tls.DialWithDialer(&net.Dialer{Timeout: 4 * time.Second}, "tcp", c.addr, &tls.Config{InsecureSkipVerify: true})
		if err != nil {
			return err
		}
		c.conn = conn
		conn.SetDeadline(time.Now().Add(10 * time.Second))
		if err = c.write(receiverID, nsConnection, payload{"type": "CONNECT"}); err != nil {
			return err
		}
		if err = c.receiver("LAUNCH"); err != nil {
			return err
		}
		if err = c.write(c.transport, nsConnection, payload{"type": "CONNECT"}); err != nil {
			return err
		}
	}
	b, err := c.call(c.transport, nsMedia, payload{"type": "LOAD", "autoplay": true, "currentTime": float64(pos) / 1000,
		"media": payload{"contentId": t.URL, "contentType": t.Mime, "streamType": "BUFFERED", "metadata": payload{"metadataType": 3, "title": t.Title, "artist": t.Artist, "albumName": t.Album,
			"images": []payload{{"url": t.Cover}}}}})
	if err != nil {
		return err
	}
	var a []mediaState
	if json.Unmarshal(b, &a) != nil || len(a) == 0 || a[0].MediaSessionID == 0 {
		return fmt.Errorf("Cast load failed")
	}
	c.session = a[0].MediaSessionID
	c.finished = false
	return nil
}
func (c *cast) control(cmd string, n int64) error {
	if c.conn == nil {
		return nil
	}
	if cmd == "volume" {
		_, err := c.call(receiverID, nsReceiver, payload{"type": "SET_VOLUME", "volume": payload{"level": float64(n) / 100}})
		return err
	}
	p := payload{"mediaSessionId": c.session, "type": map[string]string{"seek": "SEEK", "play": "PLAY", "pause": "PAUSE", "stop": "STOP"}[cmd]}
	if cmd == "seek" {
		p["currentTime"] = float64(n) / 1000
	}
	_, err := c.call(c.transport, nsMedia, p)
	return err
}
func (c *cast) poll() (status, error) {
	if err := c.receiver("GET_STATUS"); err != nil {
		return status{}, err
	}
	if c.finished {
		return status{finished: true}, nil
	}
	b, err := c.call(c.transport, nsMedia, payload{"type": "GET_STATUS"})
	if err != nil {
		return status{}, err
	}
	if c.finished {
		return status{finished: true}, nil
	}
	var a []mediaState
	if json.Unmarshal(b, &a) != nil || len(a) == 0 || a[0].MediaSessionID != c.session || a[0].PlayerState == "IDLE" {
		return status{}, fmt.Errorf("Cast playback stopped")
	}
	return status{pos: int64(a[0].CurrentTime * 1000), vol: c.volume, paused: a[0].PlayerState == "PAUSED", waiting: a[0].PlayerState == "BUFFERING"}, nil
}
func (c *cast) close() {
	if c.conn != nil {
		c.conn.Close()
		c.conn = nil
	}
	c.transport = ""
}
