package main

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"log"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"time"
)

type member struct {
	Name       string `json:"name"`
	Credential string `json:"credential"`
}
type receipt struct {
	Member   string
	Digest   string
	Revision int64
}
type state struct {
	Revision   int64
	Generation string
	Members    map[string]member
	Invites    map[string]time.Time
	Records    map[string]record
	Operations map[string]receipt
}
type app struct {
	mu    sync.Mutex
	db    database
	state state
}

func token() string { return hex.EncodeToString(randBytes()) }
func randBytes() []byte {
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return b
}
func digest(b []byte) string  { sum := sha256.Sum256(b); return hex.EncodeToString(sum[:]) }
func literal(s string) string { return "CAST(X'" + hex.EncodeToString([]byte(s)) + "' AS TEXT)" }

func openApp(path string) (*app, error) {
	db, err := connect(path)
	if err != nil {
		return nil, err
	}
	closeOnError := true
	defer func() {
		if closeOnError {
			db.close()
		}
	}()
	if _, err = db.query("CREATE TABLE IF NOT EXISTS household (id INTEGER PRIMARY KEY CHECK(id=1), payload TEXT NOT NULL)"); err != nil {
		return nil, err
	}
	initial := state{Generation: token(), Members: map[string]member{}, Invites: map[string]time.Time{}, Records: map[string]record{}, Operations: map[string]receipt{}}
	for _, name := range []string{"Mercado", "Comida fora", "Bebidas", "Moradia", "Transporte", "Saúde", "Lazer", "Empréstimos", "Outros"} {
		id := token()
		initial.Records[id] = record{ID: id, Kind: "category", Name: name, Version: 1}
	}
	data, err := json.Marshal(initial)
	if err != nil {
		return nil, err
	}
	if _, err = db.query("INSERT OR IGNORE INTO household VALUES(1," + literal(string(data)) + ")"); err != nil {
		return nil, err
	}
	a := &app{db: db}
	if err = a.load(); err != nil {
		return nil, err
	}
	closeOnError = false
	return a, nil
}
func (a *app) load() error {
	data, err := a.db.query("SELECT payload FROM household WHERE id=1")
	if err != nil {
		return err
	}
	var loaded state
	if err := json.Unmarshal([]byte(data), &loaded); err != nil {
		return err
	}
	a.state = loaded
	return nil
}
func (a *app) update(fn func(*state) error) (err error) {
	if _, err = a.db.query("BEGIN IMMEDIATE"); err != nil {
		return err
	}
	defer func() {
		if err != nil {
			_, _ = a.db.query("ROLLBACK")
			_ = a.load()
		}
	}()
	if err = a.load(); err != nil {
		return err
	}
	if err = fn(&a.state); err != nil {
		return err
	}
	data, err := json.Marshal(a.state)
	if err != nil {
		return err
	}
	if _, err = a.db.query("UPDATE household SET payload=" + literal(string(data)) + " WHERE id=1"); err != nil {
		return err
	}
	_, err = a.db.query("COMMIT")
	return err
}
func (a *app) backup(path string) error {
	a.mu.Lock()
	defer a.mu.Unlock()
	if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
		return err
	}
	_, err := a.db.query("VACUUM INTO " + literal(path))
	return err
}
func run() error {
	addr := flag.String("listen", "127.0.0.1:8085", "endereço local da API")
	dbPath := flag.String("db", "data/custos.db", "arquivo SQLite")
	backupPath := flag.String("backup", "", "cria backup no caminho informado")
	invite := flag.Bool("invite", false, "gera convite válido por 24 horas")
	revoke := flag.String("revoke", "", "revoga o acesso do participante informado")
	container := flag.Bool("container", false, "permite escutar na interface do contêiner")
	flag.Parse()
	if err := os.MkdirAll(filepath.Dir(*dbPath), 0700); err != nil {
		return err
	}
	a, err := openApp(*dbPath)
	if err != nil {
		return err
	}
	defer a.db.close()
	switch {
	case *backupPath != "":
		return a.backup(*backupPath)
	case *invite:
		code := token()
		err := a.update(func(s *state) error {
			for key, expiry := range s.Invites {
				if !expiry.After(time.Now()) {
					delete(s.Invites, key)
				}
			}
			s.Invites[digest([]byte(code))] = time.Now().Add(24 * time.Hour)
			return nil
		})
		if err == nil {
			fmt.Println(code)
		}
		return err
	case *revoke != "":
		return a.update(func(s *state) error {
			m, ok := s.Members[*revoke]
			if !ok {
				return errors.New("participante desconhecido")
			}
			m.Credential = ""
			s.Members[*revoke] = m
			s.Revision++
			return nil
		})
	}
	host, _, err := net.SplitHostPort(*addr)
	if err != nil {
		return err
	}
	if ip := net.ParseIP(host); ip == nil || (!ip.IsLoopback() && !(*container && ip.IsUnspecified())) {
		return errors.New("use um endereço de loopback e publique via proxy HTTPS privado")
	}
	server := &http.Server{Addr: *addr, Handler: a.routes(), ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 15 * time.Second, WriteTimeout: 15 * time.Second, IdleTimeout: 60 * time.Second}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	done := make(chan error, 1)
	go func() { done <- server.ListenAndServe() }()
	log.Printf("API em http://%s", *addr)
	select {
	case err = <-done:
		return err
	case <-ctx.Done():
		timeout, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		return server.Shutdown(timeout)
	}
}
func main() {
	if err := run(); err != nil && !strings.Contains(err.Error(), "Server closed") {
		log.Fatal(err)
	}
}
