package speaker

import (
	"beesonic/internal/api"
	"os"
	"testing"
)

func TestPresetNames(t *testing.T) {
	b := []byte(`<Envelope><Body><GetKeyMappingResponse><QueueContext><![CDATA[<KeyList><Key0/><Key2><Name>ProFM RO_#~2023</Name><Url>private</Url></Key2><Key4><Name>Radio ZU</Name></Key4><Key10/></KeyList>]]></QueueContext></GetKeyMappingResponse></Body></Envelope>`)
	got := presetNames(b, 6)
	if len(got) != 6 || got[0] != "" || got[1] != "ProFM RO" || got[3] != "Radio ZU" {
		t.Fatal(got)
	}
}

func TestInvalidControl(t *testing.T) {
	l := &linkPlay{}
	for _, cmd := range []api.SpeakerCommand{{Action: "eq", Value: 7}, {Action: "mute", Value: 2}, {Action: "stop"}, {Action: "overwrite"}} {
		if s, take := l.settings(cmd); s.Error == "" || take {
			t.Fatal(cmd)
		}
	}
}

func TestReadHardwareControls(t *testing.T) {
	addr := os.Getenv("TEST_SPEAKER_READ")
	if addr == "" {
		t.Skip("requires a LinkPlay receiver")
	}
	l := &linkPlay{addr: addr}
	s, _ := l.settings(api.SpeakerCommand{Action: "read"})
	if s.Error != "" || len(s.Presets) == 0 {
		t.Fatal(s)
	}
	t.Log(s)
}
