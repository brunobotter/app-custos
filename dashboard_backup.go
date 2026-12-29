package main

import (
	"log"
	"net/http"
	"os"
	"path/filepath"
	"time"
)

func (a *app) downloadBackup(w http.ResponseWriter, r *http.Request, _ string) {
	folder, err := os.MkdirTemp("", "custos-backup-")
	if err != nil {
		log.Printf("backup: %v", err)
		http.Error(w, "Não foi possível criar o backup.", http.StatusInternalServerError)
		return
	}
	defer os.RemoveAll(folder)
	filename := "custos-" + time.Now().UTC().Format("20060102-150405") + ".db"
	path := filepath.Join(folder, filename)
	if err := a.backup(path); err != nil {
		log.Printf("backup: %v", err)
		http.Error(w, "Não foi possível criar o backup.", http.StatusInternalServerError)
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Type", "application/octet-stream")
	w.Header().Set("Content-Disposition", "attachment; filename="+filename)
	http.ServeFile(w, r, path)
}
