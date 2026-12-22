package ui

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"math"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"

	"beesonic/internal/store"
)

// weather is the temperature outside, from Open-Meteo as on the TV: for a city, or for where the server's internet
// address is. It is only asked while somebody has the time and temperature on the visualizer.
type weather struct {
	mu    sync.Mutex
	known map[string]degrees // by city, lower case
}

type degrees struct {
	c     int
	err   error
	until time.Time
}

var (
	weatherHTTP  = &http.Client{Timeout: 8 * time.Second}
	weatherNow   = "https://api.open-meteo.com/v1/forecast"
	weatherPlace = "https://geocoding-api.open-meteo.com/v1/search"
	weatherHere  = "https://ipwho.is/"
)

func (w *weather) at(ctx context.Context, city string) (int, error) {
	key := strings.ToLower(city)
	w.mu.Lock()
	defer w.mu.Unlock() // one question at a time: who asks next finds the answer here
	if d, ok := w.known[key]; ok && time.Now().Before(d.until) {
		return d.c, d.err
	}
	c, err := askWeather(ctx, city)
	d := degrees{c: c, err: err, until: time.Now().Add(30 * time.Minute)}
	if err != nil {
		if ctx.Err() != nil {
			return 0, err // the asker left
		}
		d.until = time.Now().Add(time.Minute)
		log.Printf("weather: %v", err)
	}
	if w.known == nil || len(w.known) >= 100 {
		w.known = map[string]degrees{}
	}
	w.known[key] = d
	return c, err
}

func askWeather(ctx context.Context, city string) (int, error) {
	type spot struct {
		Lat *float64 `json:"latitude"`
		Lon *float64 `json:"longitude"`
	}
	var at spot
	if city == "" {
		if err := weatherGet(ctx, weatherHere, &at); err != nil {
			return 0, err
		}
	} else {
		var found struct{ Results []spot }
		if err := weatherGet(ctx, weatherPlace+"?count=1&name="+url.QueryEscape(city), &found); err != nil {
			return 0, err
		}
		if len(found.Results) > 0 {
			at = found.Results[0]
		}
	}
	if at.Lat == nil || at.Lon == nil {
		return 0, errors.New("the place was not found")
	}
	var now struct {
		Current struct{ Temperature *float64 } `json:"current_weather"`
	}
	if err := weatherGet(ctx, fmt.Sprintf("%s?latitude=%g&longitude=%g&current_weather=true", weatherNow, *at.Lat, *at.Lon), &now); err != nil {
		return 0, err
	}
	if now.Current.Temperature == nil {
		return 0, errors.New("no temperature in the answer")
	}
	return int(math.Round(*now.Current.Temperature)), nil
}

func weatherGet(ctx context.Context, address string, into any) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, address, nil)
	if err != nil {
		return err
	}
	resp, err := weatherHTTP.Do(req)
	if err != nil {
		var u *url.Error
		if errors.As(err, &u) {
			err = u.Err // without the address, which has the place in it
		}
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("%s answered %d", req.URL.Host, resp.StatusCode)
	}
	return json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(into)
}

func (s *Server) weatherNow(w http.ResponseWriter, r *http.Request, _ *store.User) {
	city := strings.TrimSpace(r.URL.Query().Get("city"))
	if len(city) > 200 {
		http.Error(w, "city too long", http.StatusBadRequest)
		return
	}
	c, err := s.weather.at(r.Context(), city)
	if err != nil {
		http.Error(w, "no temperature", http.StatusServiceUnavailable)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	_ = json.NewEncoder(w).Encode(map[string]int{"celsius": c})
}
