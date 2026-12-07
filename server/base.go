package main

import (
	"bytes"
	"net/http"
	"regexp"
	"strconv"
	"strings"
)

// Sub-path mounting: the app can be reached at "/", "/lms/...", "/beesonic/..." or "/castbox/..." (the name before BeeSonic).
// The prefix is stripped before routing, and absolute URLs in HTML/redirects are
// rewritten so the UI works under any of them (also when a proxy forwards the prefix).
var basePrefixes = []string{"/lms", "/beesonic", "/castbox"}

var attrRe = regexp.MustCompile(`((?:href|src|action|hx-get|hx-post|hx-put|hx-delete|hx-patch|hx-push-url)=")/([^/])`)

func baseMW(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		for _, p := range basePrefixes {
			if r.URL.Path == p {
				http.Redirect(w, r, p+"/", http.StatusMovedPermanently)
				return
			}
			if strings.HasPrefix(r.URL.Path, p+"/") {
				r2 := *r
				u := *r.URL
				u.Path = strings.TrimPrefix(u.Path, p)
				u.RawPath = ""
				r2.URL = &u
				bw := &baseWriter{ResponseWriter: w, base: p}
				defer bw.finish()
				next.ServeHTTP(bw, &r2)
				return
			}
		}
		next.ServeHTTP(w, r)
	})
}

type baseWriter struct {
	http.ResponseWriter
	base    string
	decided bool
	buf     *bytes.Buffer
	status  int
	pending int
}

func (b *baseWriter) decide(status int) {
	if b.decided {
		return
	}
	b.decided = true
	b.status = status
	h := b.Header()
	for _, k := range []string{"Location", "HX-Redirect", "HX-Location"} {
		if v := h.Get(k); strings.HasPrefix(v, "/") && !strings.HasPrefix(v, "//") {
			h.Set(k, b.base+v)
		}
	}
	if strings.HasPrefix(h.Get("Content-Type"), "text/html") && h.Get("Content-Encoding") == "" {
		b.buf = &bytes.Buffer{}
		h.Del("Content-Length")
	}
}

func (b *baseWriter) WriteHeader(code int) {
	if b.decided || b.pending != 0 {
		return
	}
	if b.Header().Get("Content-Type") == "" && code >= 200 && code != http.StatusNoContent && code != http.StatusNotModified && code < 300 || code == http.StatusUnauthorized {
		b.pending = code // content type not known yet: decide on first Write
		return
	}
	b.decide(code)
	if b.buf == nil {
		b.ResponseWriter.WriteHeader(code)
	}
}

func (b *baseWriter) Write(p []byte) (int, error) {
	if !b.decided {
		if b.Header().Get("Content-Type") == "" {
			b.Header().Set("Content-Type", http.DetectContentType(p))
		}
		code := http.StatusOK
		if b.pending != 0 {
			code = b.pending
		}
		b.decide(code)
		if b.buf == nil && code != http.StatusOK {
			b.ResponseWriter.WriteHeader(code)
		}
	}
	if b.buf != nil {
		return b.buf.Write(p)
	}
	return b.ResponseWriter.Write(p)
}

func (b *baseWriter) Flush() {
	if b.buf == nil {
		if f, ok := b.ResponseWriter.(http.Flusher); ok {
			f.Flush()
		}
	}
}

func (b *baseWriter) Unwrap() http.ResponseWriter { return b.ResponseWriter }

func (b *baseWriter) finish() {
	if !b.decided && b.pending == 0 {
		b.decide(http.StatusOK) // header-only responses (e.g. HX-Redirect) still need their prefix
	}
	if b.pending != 0 && !b.decided {
		b.decide(b.pending)
		b.ResponseWriter.WriteHeader(b.pending)
	}
	if b.buf == nil {
		return
	}
	out := attrRe.ReplaceAll(b.buf.Bytes(), []byte("${1}"+b.base+"/${2}"))
	out = bytes.Replace(out, []byte("<html "), []byte(`<html data-base="`+b.base+`" `), 1)
	b.Header().Set("Content-Length", strconv.Itoa(len(out)))
	b.ResponseWriter.WriteHeader(b.status)
	_, _ = b.ResponseWriter.Write(out)
	b.buf = nil
}
