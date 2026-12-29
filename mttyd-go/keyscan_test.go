package main

import (
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
)

func TestKeysScan(t *testing.T) {
	h := chatHub(t)
	const mark = "MARKED"                                 // in each value: the answer must not have it
	token := "gh" + "p_" + mark + strings.Repeat("a", 30) // built here: the commit hook looks for tokens
	private := "-----BEGIN " + "PRIVATE KEY-----\n" + mark + "\n-----END " + "PRIVATE KEY-----\n"
	put := func(rel, text string) { writeFile(t, filepath.Join(h.home, rel), text, 0o600) }
	gen := func(path string, more ...string) {
		_ = os.MkdirAll(filepath.Dir(path), 0o700)
		if b, err := exec.Command("ssh-keygen", append([]string{"-q", "-f", path}, more...)...).CombinedOutput(); err != nil {
			t.Fatal(string(b))
		}
	}
	ssh := filepath.Join(h.home, ".ssh")
	gen(filepath.Join(ssh, "id_a"), "-t", "ed25519", "-N", "", "-C", "me@pc")
	gen(filepath.Join(ssh, "locked"), "-t", "ecdsa", "-N", "secret", "-C", "x")
	_ = os.Remove(filepath.Join(ssh, "locked.pub"))
	put(".ssh/known_hosts", "x")
	put(".android/debug.keystore", mark)
	put("projects/app/a.jks", mark)
	put("projects/app/cert.p12", mark)
	put("projects/app/server.pem", private)
	put("projects/app/ca.pem", "-----BEGIN CERTIFICATE-----\n")
	put("AuthKey.p8", private)
	put("Downloads/sa.json", `{"type":"service_account","project_id":"my-app","private_key":"`+mark+`"}`)
	put("Downloads/odd.json", `{"type":"service_account","project_id":"`+token+`","private_key":"`+mark+`"}`)
	put("projects/app/package.json", `{"private_key":1}`)
	put("projects/app/.env", "# x\nGITHUB_TOKEN="+token+"\nexport GH_PAT='"+mark+"'\nPORT=80\nNEXT_PUBLIC_KEY=x\nEMPTY_KEY=\nFROM_KEY=$OTHER\n")
	put("projects/app/api/.env.local", "OPENAI_API_KEY="+mark+"\nAWS_SECRET="+mark+"\n")
	put("projects/app/.env.example", "A_KEY=x\n")
	put("projects/a/b/c/d/.env", "DEEP_KEY=x\n")
	put("projects/app/node_modules/.env", "A_KEY=x\n")
	put(".bashrc", "alias a=b\npass show x\nexport HF_TOKEN=\""+mark+"\"\n"+token+"\n")
	put(".config/fish/config.fish", "set -gx GROQ_API_KEY "+mark+"\nset -q FOO_KEY\n")
	put(".config/tool.env", "TAVILY_API_KEY="+mark+"\n")
	put(".netrc", "machine api.example.com login bob password "+mark+"\nmachine "+token+" login x password y\n")
	put(".git-credentials", "https://bob:"+token+"@github.com\nhttps://"+token+"\nhttps://a.b:1/"+mark+"@x.org\n"+token+"\n")
	put(".npmrc", "prefix=/x\n//registry.npmjs.org/:_authToken="+token+"\n//npm.example.com/:_authToken=${NPM_TOKEN}\n")
	put(".pypirc", "[distutils]\nindex-servers = pypi\n[pypi]\npassword = "+mark+"\n["+token+"]\n")
	put(".docker/config.json", `{"auths":{"https://index.docker.io/v1/":{"auth":"`+mark+`"},"ghcr.io":{},"`+token+`":{"auth":"x"}}}`)
	put(".aws/credentials", "[default]\naws_access_key_id = "+mark+"\naws_secret_access_key = "+mark+"\n[work]\n")
	put(".kube/config", "current-context: prod\nusers:\n- user:\n    token: "+mark+"\n")
	put(".config/gh/hosts.yml", "github.com:\n    user: bob\n    oauth_token: "+token+"\n")
	put(".config/rclone/rclone.conf", "[drive]\ntoken = "+mark+"\n")
	put(".cloudflared/5b0c.json", `{"TunnelSecret":"`+mark+`"}`)
	put(".cloudflared/config.yml", "tunnel: x\n")

	// The login places of the agents: nothing of them comes, also not through a link. A link out of the home folder and a big file neither.
	skipped := append([]string{".claude", ".claude-work", ".aider.conf"}, keySkip...)
	for _, d := range skipped {
		put(d+"/x.jks", mark)
		put(d+"/key.p8", private)
	}
	link := func(to, rel string) {
		if err := os.Symlink(to, filepath.Join(h.home, rel)); err != nil {
			t.Fatal(err)
		}
	}
	gen(filepath.Join(h.home, ".codex/key"), "-t", "ed25519", "-N", "")
	link(filepath.Join(h.home, ".codex/key"), ".ssh/linked")
	outside := filepath.Join(t.TempDir(), "out")
	writeFile(t, outside, "OUT_KEY=x\n", 0o600)
	link(outside, ".zshrc")
	put("dotfiles/profile", "MISTRAL_API_KEY="+mark+"\n")
	link(filepath.Join(h.home, "dotfiles/profile"), ".profile")
	put(".zshenv", "BIG_KEY=x\n"+strings.Repeat("#", keyFileMax))

	r := h.scanKeys()
	got := map[string]string{}
	for _, f := range r["found"].([]Msg) {
		rel, _ := filepath.Rel(h.home, f.Str("path"))
		got[rel] = fmt.Sprint(f.Str("service"), " | ", f.Str("what"), " | ", strings.Join(f["names"].([]string), " "))
	}
	print := func(file string) string {
		out, _ := exec.Command("ssh-keygen", "-lf", filepath.Join(ssh, file)).Output()
		return strings.Fields(string(out))[1]
	}
	want := map[string]string{
		".ssh/id_a": "ssh | SSH key | me@pc ssh-ed25519 " + print("id_a.pub"), ".ssh/locked": "ssh | SSH key | ecdsa-sha2-nistp256 " + print("locked"),
		".android/debug.keystore": "android | Keystore | ", "projects/app/a.jks": "android | Keystore | ", "projects/app/cert.p12": " | Certificate | ",
		"projects/app/server.pem": " | Private key | ", "AuthKey.p8": "apple | Key file | ",
		"Downloads/sa.json": "google | Service account | my-app", "Downloads/odd.json": "google | Service account | ",
		"projects/app/.env": "github | Variables | GITHUB_TOKEN GH_PAT", "projects/app/api/.env.local": " | Variables | OPENAI_API_KEY AWS_SECRET",
		".bashrc": "huggingface | Variables | HF_TOKEN", ".config/fish/config.fish": "groq | Variables | GROQ_API_KEY", ".config/tool.env": "tavily | Variables | TAVILY_API_KEY",
		".profile": "mistral | Variables | MISTRAL_API_KEY", ".netrc": " | Logins | api.example.com", ".git-credentials": "github | Git logins | github.com",
		".npmrc": "npm | Token | registry.npmjs.org", ".pypirc": "pypi | Token | pypi", ".docker/config.json": "docker | Logins | index.docker.io",
		".aws/credentials": "aws | Access keys | default work", ".kube/config": "kubernetes | Config | prod", ".config/gh/hosts.yml": "github | Login | github.com",
		".config/rclone/rclone.conf": "rclone | Config | drive", ".cloudflared/5b0c.json": "cloudflare | Tunnel | ",
	}
	for k, v := range want {
		if got[k] != v {
			t.Errorf("%s:\n got %q\nwant %q", k, got[k], v)
		}
	}
	for k, v := range got {
		if _, ok := want[k]; !ok {
			t.Errorf("not wanted: %s %q", k, v)
		}
	}
	b, _ := encodeJSON(r)
	log, _ := os.ReadFile(filepath.Join(h.configDir, "errors.log"))
	for _, s := range []string{mark, token, "PRIVATE"} {
		if strings.Contains(string(b)+string(log), s) {
			t.Errorf("a value goes out: %s", b)
		}
	}

	for i := range keyRowsMax + 20 {
		put(fmt.Sprintf("projects/many/%03d.jks", i), "x")
	}
	same(t, "at most", len(h.scanKeys()["found"].([]Msg)), keyRowsMax)
}

func TestKeysScanGPG(t *testing.T) {
	h := chatHub(t)
	short, err := os.MkdirTemp("/tmp", "g") // the socket of gpg-agent
	if err != nil {
		t.Fatal(err)
	}
	defer os.RemoveAll(short)
	defer func() { _ = exec.Command("gpgconf", "--homedir", short, "--kill", "all").Run() }()
	if b, err := exec.Command("gpg", "--homedir", short, "--batch", "--passphrase", "", "--quick-gen-key", "Me: X <me@x>", "ed25519", "sign").CombinedOutput(); err != nil {
		t.Skipf("gpg does not run here: %s", b)
	}
	_ = exec.Command("gpgconf", "--homedir", short, "--kill", "all").Run()
	if b, err := exec.Command("cp", "-r", short, filepath.Join(h.home, ".gnupg")).CombinedOutput(); err != nil {
		t.Log(string(b))
	}
	list := h.scanKeys()["found"].([]Msg)
	if len(list) != 1 || list[0]["service"] != "gpg" || len(list[0]["names"].([]string)) != 2 || list[0]["names"].([]string)[0] != "Me: X <me@x>" {
		t.Errorf("%v", list)
	}
}

func TestKeysScanPresentationAndNewSources(t *testing.T) {
	h := chatHub(t)
	const secret = "kkkkkkkk5678"
	put := func(rel, text string) { writeFile(t, filepath.Join(h.home, rel), text, 0o600) }
	gen := func(path string, more ...string) {
		_ = os.MkdirAll(filepath.Dir(path), 0o700)
		if b, err := exec.Command("ssh-keygen", append([]string{"-q", "-f", path}, more...)...).CombinedOutput(); err != nil {
			t.Fatal(string(b))
		}
	}

	ssh := filepath.Join(h.home, ".ssh")
	gen(filepath.Join(ssh, "id_ed25519"), "-t", "ed25519", "-N", "", "-C", "me@laptop")
	gen(filepath.Join(ssh, "id_ed25519_amd"), "-t", "ed25519", "-N", "", "-C", "ignored@comment")
	gen(filepath.Join(ssh, "id_pixel"), "-t", "ed25519", "-N", "", "-C", "pixel-phone")
	gen(filepath.Join(ssh, "colab_doosha"), "-t", "ed25519", "-N", "", "-C", "")
	put(".ssh/config", "Host amd amd-box\n  IdentityFile ~/.ssh/id_ed25519_amd\nHost *\n  IdentityFile ~/.ssh/id_ed25519\n")

	// Three debug keystores + release keystore: must have distinct titles/details
	put(".android/debug.keystore", secret)
	put("projects/alpha/app/debug.keystore", secret)
	put("projects/beta/app/debug.keystore", secret)
	put("projects/alpha/wear/debug.keystore", secret)
	put("projects/alpha/release.jks", secret)

	put(".config/gh/hosts.yml", "github.com:\n    oauth_token: "+secret+"\n")
	put(".config/rclone/rclone.conf", "[gdrive]\ntoken = "+secret+"\n[b2]\nkey = "+secret+"\n")
	put(".config/.wrangler/config/default.toml", "oauth_token = \""+secret+"\"\n")
	put(".wrangler/config/default.toml", "refresh_token = \""+secret+"\"\n")
	put(".config/wrangler/config/default.toml", "oauth_token = \""+secret+"\"\n")
	put("projects/worker/.dev.vars", "DISCORD_WEBHOOK=https://discord.com/api/webhooks/1/"+secret+"\n")
	put("projects/hooks/.env", "ALERT_WEBHOOK_URL=https://example.com/"+secret+"\n")
	put(".local/share/python_keyring/keyring_pass.cfg", "[my_2Dservice]\nuser = "+secret+"\n[other_2Eapp]\npass = "+secret+"\n")

	put(".local/share/com.vercel.cli/auth.json", `{"token":"`+secret+`"}`)
	put(".config/netlify/config.json", `{"users":{"1":{"auth":{"token":"`+secret+`"}}}}`)
	put(".supabase/access-token", secret+"\n")
	put(".fly/config.yml", "access_token: "+secret+"\n")
	put(".config/configstore/firebase-tools.json", `{"tokens":{"refresh_token":"`+secret+`"},"user":{"email":"dev@example.com"}}`)
	put(".config/stripe/config.toml", "[default]\ntest_mode_api_key = \""+secret+"\"\n")
	put(".netrc", "machine api.heroku.com\n  login dev@example.com\n  password "+secret+"\n")
	put(".terraform.d/credentials.tfrc.json", `{"credentials":{"app.terraform.io":{"token":"`+secret+`"}}}`)
	put(".config/tailscale/tailscaled.state", `{"_current-profile":"p1","MachineKey":"`+secret+`"}`)
	put(".config/gcloud/application_default_credentials.json", `{"refresh_token":"`+secret+`","quota_project_id":"my-gcp"}`)
	put(".config/gcloud/credentials.db", "SQLite format 3\x00"+secret)

	r := h.scanKeys()
	rows := r["found"].([]Msg)
	byRel := map[string]Msg{}
	seenVisible := map[string]string{}
	for _, row := range rows {
		rel, _ := filepath.Rel(h.home, row.Str("path"))
		byRel[rel] = row
		vis := row.Str("title") + "\x00" + row.Str("detail")
		if prev, dup := seenVisible[vis]; dup {
			t.Errorf("duplicate visible row %q for %s and %s", vis, prev, rel)
		}
		seenVisible[vis] = rel
		if row.Str("title") == "" || row.Str("icon") == "" {
			t.Errorf("missing title or icon on %s: %v", rel, row)
		}
	}

	check := func(rel, title, detail, icon string) {
		t.Helper()
		row, ok := byRel[rel]
		if !ok {
			t.Errorf("missing %s", rel)
			return
		}
		if row.Str("title") != title || row.Str("detail") != detail || row.Str("icon") != icon {
			t.Errorf("%s: got (%q, %q, %q), want (%q, %q, %q)", rel, row.Str("title"), row.Str("detail"), row.Str("icon"), title, detail, icon)
		}
	}

	check(".ssh/id_ed25519", "SSH key", "me@laptop", "computer")
	check(".ssh/id_ed25519_amd", "SSH key", "amd, amd-box", "computer")
	check(".ssh/id_pixel", "SSH key", "pixel-phone", "phone")
	check(".ssh/colab_doosha", "Google Colab", "doosha", "googlecolab")
	check(".android/debug.keystore", "Android debug key", "all projects", "android")
	check("projects/beta/app/debug.keystore", "Android debug key", "beta", "android")
	check("projects/alpha/release.jks", "App signing key", "alpha", "android")
	check(".config/gh/hosts.yml", "GitHub login", "github.com", "github")
	check(".config/rclone/rclone.conf", "rclone", "gdrive, b2", "rclone")
	check("projects/worker/.dev.vars", "Discord variables", "worker", "discord")
	check("projects/hooks/.env", "Env variables", "hooks", "key")
	check(".local/share/python_keyring/keyring_pass.cfg", "Python keyring", "my-service, other.app", "key")
	check(".local/share/com.vercel.cli/auth.json", "Vercel login", "", "vercel")
	check(".config/netlify/config.json", "Netlify login", "", "netlify")
	check(".supabase/access-token", "Supabase CLI", "", "supabase")
	check(".fly/config.yml", "Fly.io login", "", "flydotio")
	check(".config/configstore/firebase-tools.json", "Firebase login", "dev@example.com", "firebase")
	check(".config/stripe/config.toml", "Stripe CLI", "default", "stripe")
	check(".netrc", "Heroku login", "api.heroku.com", "cloud")
	check(".terraform.d/credentials.tfrc.json", "Terraform login", "app.terraform.io", "terraform")
	check(".config/tailscale/tailscaled.state", "Tailscale login", "", "tailscale")
	check(".config/gcloud/application_default_credentials.json", "Google Cloud ADC", "my-gcp", "googlecloud")
	check(".config/gcloud/credentials.db", "Google Cloud login", "", "googlecloud")

	// All 3 wrangler paths must be found and disambiguated
	for _, rel := range []string{".config/.wrangler/config/default.toml", ".wrangler/config/default.toml", ".config/wrangler/config/default.toml"} {
		row, ok := byRel[rel]
		if !ok || row.Str("title") != "Cloudflare login" || row.Str("icon") != "cloudflare" {
			t.Errorf("wrangler %s: %v", rel, row)
		}
	}

	b, _ := encodeJSON(r)
	log, _ := os.ReadFile(filepath.Join(h.configDir, "errors.log"))
	if strings.Contains(string(b)+string(log), secret) {
		t.Errorf("secret value leaked: %s", b)
	}
}
