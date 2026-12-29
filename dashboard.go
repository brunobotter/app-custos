package main

import (
	"embed"
	"net/http"
)

//go:embed dashboard.html
var dashboardFiles embed.FS

func dashboard(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Security-Policy", "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'")
	http.ServeFileFS(w, r, dashboardFiles, "dashboard.html")
}
