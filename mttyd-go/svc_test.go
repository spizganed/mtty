package main

import "testing"

// The form of a server goes to the phone as it is, and the errors of its fields come back.
func TestServerFormReachesTheApp(t *testing.T) {
	h := chatHub(t)
	phone, pc := chatDial(t, h), chatDial(t, h)
	pc.send(Msg{"t": "svc", "cmd": "save", "id": "web", "entry": Msg{"port": "80"}})
	ask := phone.wait("svc", func(m Msg) bool { return m["t"] == "svc" })
	entry, _ := ask["entry"].(map[string]any)
	eq(t, "the form", argStr(entry, "port"), "80")
	phone.send(Msg{"t": "svc", "req": ask["req"], "ok": false, "errors": Msg{"port": "Port must be 1024–65535."}})
	res := pc.wait("svc-res", func(m Msg) bool { return m["t"] == "svc-res" })
	errors, _ := res["errors"].(map[string]any)
	eq(t, "the error", argStr(errors, "port"), "Port must be 1024–65535.")
}
