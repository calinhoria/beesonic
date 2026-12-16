package speaker

import (
	"beesonic/internal/api"
	"encoding/json"
	"encoding/xml"
	"fmt"
	"io"
	"net/http"
	"strconv"
	"strings"
	"time"
)

func (l *linkPlay) soap(action string, value int) ([]byte, error) {
	ns, path := "urn:schemas-upnp-org:service:RenderingControl:1", "rendercontrol1"
	args := fmt.Sprintf("<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredEqualizer>%d</DesiredEqualizer>", value)
	if action == "GetKeyMapping" {
		ns, path, args = "urn:schemas-wiimu-com:service:PlayQueue:1", "PlayQueue1", ""
	}
	body := fmt.Sprintf(`<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:%s xmlns:u="%s">%s</u:%s></s:Body></s:Envelope>`, action, ns, args, action)
	l.mu.RLock()
	addr := l.addr
	l.mu.RUnlock()
	req, err := http.NewRequest("POST", "http://"+addr+":49152/upnp/control/"+path, strings.NewReader(body))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "text/xml; charset=utf-8")
	req.Header.Set("SOAPAction", strconv.Quote(ns+"#"+action))
	resp, err := localHTTP.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		return nil, fmt.Errorf("UPnP status %d", resp.StatusCode)
	}
	return io.ReadAll(io.LimitReader(resp.Body, 512<<10))
}

func presetNames(b []byte, count int) []string {
	var envelope struct {
		Context string `xml:"Body>GetKeyMappingResponse>QueueContext"`
	}
	var list struct {
		Keys []struct {
			XMLName xml.Name
			Name    string
		} `xml:",any"`
	}
	if xml.Unmarshal(b, &envelope) != nil || xml.Unmarshal([]byte(envelope.Context), &list) != nil {
		return nil
	}
	names := make([]string, count)
	for _, key := range list.Keys {
		n, err := strconv.Atoi(strings.TrimPrefix(key.XMLName.Local, "Key"))
		if err == nil && n > 0 && n <= count {
			name, _, _ := strings.Cut(key.Name, "_#~")
			names[n-1] = strings.TrimSpace(name)
		}
	}
	return names
}

func (l *linkPlay) settings(cmd api.SpeakerCommand) (api.SpeakerSettings, bool) {
	var result api.SpeakerSettings
	fail := func(message string) (api.SpeakerSettings, bool) { return api.SpeakerSettings{Error: message}, false }
	n := cmd.Value
	takeover := false
	switch cmd.Action {
	case "read", "preset":
		b, err := l.request("getStatusEx")
		var info struct {
			Count string `json:"preset_key"`
		}
		if err != nil || json.Unmarshal(b, &info) != nil {
			return fail("Speaker unavailable")
		}
		count, _ := strconv.Atoi(info.Count)
		if count > 0 && count <= 10 {
			keys, _ := l.soap("GetKeyMapping", 0)
			result.Presets = presetNames(keys, count)
		}
		if cmd.Action == "preset" {
			if n < 1 || n > len(result.Presets) || result.Presets[n-1] == "" {
				return fail("Preset unavailable")
			}
			reply, err := l.request(fmt.Sprintf("MCUKeyShortClick:%d", n))
			if err != nil || strings.TrimSpace(string(reply)) != "OK" {
				return fail("Speaker rejected preset")
			}
			l.preset = n
			takeover = true
		}
	case "stop":
		if l.preset == 0 || l.command("stop") != nil {
			return fail("Cannot stop preset")
		}
		l.preset = 0
	case "mute":
		if n < 0 || n > 1 || l.command(fmt.Sprintf("mute:%d", n)) != nil {
			return fail("Cannot change mute")
		}
	case "eq":
		if n < 0 || n > 6 {
			return fail("Invalid equalizer mode")
		}
		if _, err := l.soap("SetEqualizer", n); err != nil {
			return fail("Equalizer unavailable")
		}
	case "status":
	default:
		return fail("Unknown control")
	}
	if cmd.Action != "read" && cmd.Action != "status" {
		time.Sleep(250 * time.Millisecond)
	}
	b, err := l.request("getPlayerStatus")
	var state struct{ Mute, EQ, Status string }
	if err != nil || json.Unmarshal(b, &state) != nil {
		return api.SpeakerSettings{Error: "Cannot read speaker status"}, takeover
	}
	if state.Status == "stop" && !takeover {
		l.preset = 0
	}
	result.Preset = l.preset
	result.Loading = l.preset != 0 && (state.Status == "load" || state.Status == "stop")
	result.Mute = state.Mute == "1"
	result.EQ, err = strconv.Atoi(state.EQ)
	if err != nil {
		result.EQ = -1
	}
	if (cmd.Action == "eq" && result.EQ != n) || (cmd.Action == "mute" && state.Mute != strconv.Itoa(n)) {
		result.Error = "Speaker did not confirm the change"
	}
	return result, takeover
}
