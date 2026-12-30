package main

import (
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

func TestOnlineNeedsOneHost(t *testing.T) {
	up := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(http.StatusGatewayTimeout) }))
	defer up.Close()
	down := httptest.NewServer(http.NotFoundHandler())
	down.Close()
	if !online(3*time.Second, down.URL, up.URL) {
		t.Error("one host answers, but it says offline")
	}
	if online(3*time.Second, down.URL) {
		t.Error("no host answers, but it says online")
	}
}
