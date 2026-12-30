package main

import (
	"encoding/json"
	"net"
	"os"
	"path/filepath"
	"testing"
)

func TestOpenCodePortTaken(t *testing.T) {
	home := t.TempDir()
	path := filepath.Join(home, ".config", "opencode", "service.json")
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	taken := ln.Addr().(*net.TCPAddr).Port
	writeConf := func() {
		raw, _ := json.Marshal(map[string]any{"password": "x", "port": taken})
		if err := writeAtomicFile(path, raw, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	read := func() (c struct {
		Password string
		Port     int
	}) {
		raw, _ := os.ReadFile(path)
		_ = json.Unmarshal(raw, &c)
		return c
	}
	writeConf()
	openCodePort(home)
	if c := read(); c.Port == taken || c.Port == 0 || c.Password != "x" {
		t.Fatalf("taken port: %+v", c)
	}
	free := read().Port
	openCodePort(home)
	if got := read().Port; got != free {
		t.Fatalf("a free port stays: %d, got %d", free, got)
	}
}
