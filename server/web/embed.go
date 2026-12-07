// Package web embeds the templates and compiled static assets.
package web

import "embed"

//go:embed templates static
var FS embed.FS
