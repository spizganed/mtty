package main

import (
	"io"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestFormatURL(t *testing.T) {
	for in, want := range map[string]string{
		"https://api.deepseek.com/anthropic":  "https://api.deepseek.com/anthropic",
		"https://openrouter.ai/api/v1":        "https://openrouter.ai/api",
		"https://api.anthropic.com/v1/models": "https://api.anthropic.com",
		"http://localhost:8080/v1/messages/":  "http://localhost:8080",
	} {
		if got, err := apFormatURL(in, true); err != nil || got != want {
			t.Errorf("%s: %q %v, want %q", in, got, err, want)
		}
	}
	if got, _ := apFormatURL("https://api.groq.com/openai/v1", false); got != "https://api.groq.com/openai/v1" {
		t.Error("an OpenAI address keeps /v1:", got)
	}
	if _, err := apFormatURL("http://example.com/v1", true); err == nil {
		t.Error("plain http to the internet")
	}
}

// Both formats: the path, the header of the key and the answer that counts.
func TestProviderCalls(t *testing.T) {
	var got []string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		got = append(got, r.URL.Path+" x="+r.Header.Get("x-api-key")+" a="+r.Header.Get("Authorization")+" v="+r.Header.Get("anthropic-version"))
		switch {
		case strings.HasSuffix(r.URL.Path, "/models"):
			io.WriteString(w, `{"data":[{"id":"m1"}]}`)
		case r.URL.Path == "/v1/messages" && strings.Contains(string(body), `"max_tokens":1`):
			io.WriteString(w, `{"type":"message","content":[]}`)
		case r.URL.Path == "/v1/chat/completions":
			io.WriteString(w, `{"choices":[]}`)
		default:
			w.WriteHeader(404)
		}
	}))
	defer srv.Close()
	key := "secret"
	for _, c := range []struct {
		url       string
		anthropic bool
		want      []string
	}{
		{srv.URL, true, []string{"/v1/models x=secret a= v=2023-06-01", "/v1/messages x=secret a= v=2023-06-01"}},
		{srv.URL + "/v1", false, []string{"/v1/models x= a=Bearer secret v=", "/v1/chat/completions x= a=Bearer secret v="}},
	} {
		got = nil
		if m, err := apFetchModels(c.url, &key, c.anthropic, time.Second); err != nil || len(m) != 1 {
			t.Fatal(m, err)
		}
		if err := apTestProvider(c.url, &key, c.anthropic, "m1", time.Second); err != nil {
			t.Fatal(err)
		}
		if strings.Join(got, "|") != strings.Join(c.want, "|") {
			t.Errorf("%v, want %v", got, c.want)
		}
	}
	// An OpenAI server tested as Anthropic says so, and does not pass.
	if err := apTestProvider(srv.URL+"/v1", &key, true, "m1", time.Second); err == nil {
		t.Error("the wrong format passed")
	}
}

// What a save writes for each agent, a change of the format, and the removal.
func TestProviderSaveFormats(t *testing.T) {
	dir := t.TempDir()
	h := &Hub{home: dir, configDir: filepath.Join(dir, "conf")}
	writeText(t, filepath.Join(h.apPiDir(), "models.json"), emptyPiModels)
	writeText(t, filepath.Join(h.apOmpDir(), "models.json"), emptyPiModels)
	read := func(path, parent, id string) Msg {
		o, err := apReadObject(path)
		if err != nil {
			t.Fatal(err)
		}
		return Msg(mapOf(mapOf(o[parent])[id]))
	}
	check := func(npm, ocURL, ocKey, api, url, auth string) {
		t.Helper()
		oc := read(h.apOpenCodeFile(), "provider", "my-server")
		opts := Msg(mapOf(oc["options"]))
		if oc.Str("npm") != npm || opts.Str("baseURL") != ocURL || opts.Str("apiKey") != ocKey {
			t.Error("opencode:", oc)
		}
		pi := read(filepath.Join(h.apPiDir(), "models.json"), "providers", "my-server")
		omp := read(filepath.Join(h.apOmpDir(), "models.yml"), "providers", "my-server")
		if pi.Str("api") != api || pi.Str("baseUrl") != url || pi.Str("auth") != "" || omp.Str("api") != api || omp.Str("baseUrl") != url || omp.Str("auth") != auth {
			t.Error("pi:", pi, "omp:", omp)
		}
	}
	m := Msg{"name": "My Server", "baseUrl": "https://example.com/v1", "format": "anthropic", "key": "kkkkkkkkkkkk5678", "models": []any{"m1"}}
	if _, err := h.apProviderSave(m); err != nil {
		t.Fatal(err)
	}
	check("@ai-sdk/anthropic", "https://example.com/v1", "{env:MTTY_KEY_MY_SERVER}", "anthropic-messages", "https://example.com", "apiKey")
	list, err := h.apProviderList()
	if err != nil || list["list"].([]Msg)[0]["format"] != "anthropic" {
		t.Fatal(list, err)
	}
	// The /v1 of this address is kept only as OpenAI: that is another stored address, so the key is asked again.
	m["id"], m["key"], m["format"] = "my-server", "", "openai"
	if _, err := h.apProviderSave(m); err == nil || err.Error() != apKeyAgain {
		t.Fatal("want the key again:", err)
	}
	m["key"] = "kkkkkkkkkkkk5678"
	if _, err := h.apProviderSave(m); err != nil {
		t.Fatal(err)
	}
	check("@ai-sdk/openai-compatible", "https://example.com/v1", "{env:MTTY_KEY_MY_SERVER}", "openai-completions", "https://example.com/v1", "")
	// No key: the SDK of OpenCode must not pick up the ANTHROPIC_API_KEY of the user.
	delete(m, "id")
	m["name"], m["key"], m["format"] = "Local", "", "anthropic"
	if _, err := h.apProviderSave(m); err != nil {
		t.Fatal(err)
	}
	if o := Msg(mapOf(read(h.apOpenCodeFile(), "provider", "local")["options"])); o.Str("apiKey") != "none" {
		t.Error(o)
	}
	if err := h.apProviderRemove("my-server"); err != nil {
		t.Fatal(err)
	}
	if len(read(h.apOpenCodeFile(), "provider", "my-server")) != 0 || h.apEnvKey("MTTY_KEY_MY_SERVER") != "" {
		t.Error("not removed")
	}
}
