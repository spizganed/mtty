package main

import (
	"bytes"
	"cmp"
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"encoding/pem"
	"io"
	"io/fs"
	"maps"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"syscall"
	"time"
)

// The keys that lie in Linux (`keys-scan`): the file, the service and names, never a value. A name goes out only through
// keyFinds.add, which drops what looks like a value. No error of a file goes to a log: it could hold a part of the file.

const (
	keyFileMax   = 1 << 20
	keyJSONMax   = 16 << 10 // a service account has about 2 KB
	keyJSONReads = 3000
	keyWalkDepth = 4
	keyWalkMax   = 50000
	keyRowsMax   = 100
	keyNamesMax  = 20
)

// keySkip are the places in the home folder that no scan reads: the agents keep their logins there.
var keySkip = []string{".codex", ".gemini", ".antigravity", ".hermes", ".cursor", ".grok", ".dsh", ".pi", ".omp", ".opencode", ".copilot", ".qwen", ".kimi", ".factory",
	".continue", ".codeium", ".config/mtty", ".config/opencode", ".config/cursor", ".config/github-copilot", ".config/goose", ".config/amp",
	".local/share/opencode", ".local/share/cursor-agent", ".local/share/amp", ".local/share/goose", ".local/share/mtty", ".cache"}

// keySkipped also holds for all of Claude Code (.claude, .claude.json, .claude-<account>) and of Aider.
func keySkipped(home, path string) bool {
	rel, err := filepath.Rel(home, path)
	if err != nil {
		return false
	}
	return strings.HasPrefix(rel, ".claude") || strings.HasPrefix(rel, ".aider") || slices.ContainsFunc(keySkip, func(s string) bool { return rel == s || strings.HasPrefix(rel, s+"/") })
}

type keyFinds struct {
	home, real string // real: with no link in it
	rows       []Msg
	seen       map[string]bool
}

// read gives a file of the user: at most 1 MB, not in a skipped folder, and no link that leads out of the home folder.
func (k *keyFinds) read(path string) []byte {
	real, err := filepath.EvalSymlinks(path)
	if err != nil || keySkipped(k.home, path) || keySkipped(k.real, real) || !strings.HasPrefix(real, k.real+"/") {
		return nil
	}
	f, err := os.OpenFile(real, os.O_RDONLY|syscall.O_NOFOLLOW|syscall.O_NONBLOCK, 0)
	if err != nil {
		return nil
	}
	defer f.Close()
	if st, err := f.Stat(); err != nil || !st.Mode().IsRegular() || st.Size() > keyFileMax {
		return nil
	}
	b, _ := io.ReadAll(io.LimitReader(f, keyFileMax))
	return b
}

var (
	// Values that have the shape of a name: the known starts of tokens, and a long run of letters and digits.
	keyValueRe = regexp.MustCompile(`(?i)^(?:(?:sk|rk|pk|gh[opusr]|github_pat|glpat|hf|npm|pypi|xox[a-z]|dckr_pat|whsec|r8|tvly|gsk|tskey|sntrys|lin_api|ntn)[-_]|akia|asia|aiza|ya29)[A-Za-z0-9_.-]{12,}$|[A-Za-z0-9+/=]{32,}`)
	keyVarRe   = regexp.MustCompile(`^\s*(?:(?:export\s+)?([A-Za-z_][A-Za-z0-9_]{1,63})\s*=\s*|set\s+(?:-\S+\s+)+([A-Za-z_][A-Za-z0-9_]{1,63})\s+)(\S.*)$`)
	keyNameRe  = regexp.MustCompile(`(?i)(?:KEY|KEY_ID|TOKEN|SECRET|PASS|PASSWORD|PASSWD|PASSPHRASE|CREDENTIALS?|PAT|DSN|DATABASE_URL)$`)
	keyDomain  = regexp.MustCompile(`^(?:localhost|(?:[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?\.)+[A-Za-z0-9-]+)(?::[0-9]{1,5})?$`)
	keySection = regexp.MustCompile(`(?m)^\s*\[([^\]\r\n]{1,64})\]\s*$`)
	ghHostRe   = regexp.MustCompile(`(?m)^([A-Za-z0-9.-]+):\s*$`)
	kubeNameRe = regexp.MustCompile(`(?m)^current-context:\s*"?([^\s"]+)"?\s*$`)
)

func (k *keyFinds) add(path, service, what string, names ...string) {
	k.addNamed(path, service, what, slices.DeleteFunc(names, func(n string) bool { return keyValueRe.MatchString(n) }))
}

// addNamed is for names that are public for sure, such as a fingerprint.
func (k *keyFinds) addNamed(path, service, what string, names []string) {
	list := []string{}
	for _, n := range names {
		if n = strings.TrimSpace(n); n != "" && len(n) <= 100 && !slices.Contains(list, n) && len(list) < keyNamesMax {
			list = append(list, n)
		}
	}
	k.rows = append(k.rows, Msg{"path": path, "service": service, "what": what, "names": list})
}

func (h *Hub) scanKeys() Msg {
	k := &keyFinds{home: h.home, real: h.home, rows: []Msg{}, seen: map[string]bool{}}
	if real, err := filepath.EvalSymlinks(h.home); err == nil {
		k.real = real
	}
	k.ssh()
	k.gpg()
	k.known()
	k.walk(h.home, false)
	k.walk(filepath.Join(h.home, "projects"), true)
	slices.SortStableFunc(k.rows, func(a, b Msg) int { // those with no service come last
		x, y := cmp.Or(a.Str("service"), "~"), cmp.Or(b.Str("service"), "~")
		return cmp.Or(cmp.Compare(x, y), cmp.Compare(a.Str("path"), b.Str("path")))
	})
	return Msg{"t": "keys-scan", "found": k.rows[:min(len(k.rows), keyRowsMax)]}
}

func hasPrivateKey(b []byte) bool { return bytes.Contains(b, []byte("PRIVATE KEY-----")) }

func (k *keyFinds) ssh() {
	dir := filepath.Join(k.home, ".ssh")
	entries, _ := os.ReadDir(dir)
	for _, e := range entries {
		path := filepath.Join(dir, e.Name())
		block, _ := pem.Decode(k.read(path))
		if block == nil || !strings.HasSuffix(block.Type, "PRIVATE KEY") {
			continue
		}
		comment, blob := "", openSSHPublic(block.Bytes)
		if f := strings.SplitN(strings.TrimSpace(string(k.read(path+".pub"))), " ", 3); len(f) > 1 {
			if own, err := base64.StdEncoding.DecodeString(f[1]); err == nil && (blob == nil || bytes.Equal(own, blob)) {
				if blob = own; len(f) > 2 && !keyValueRe.MatchString(f[2]) {
					comment = f[2]
				}
			}
		}
		names := []string{comment}
		if kind, _, ok := sshCut(blob); ok && len(kind) < 64 {
			sum := sha256.Sum256(blob)
			names = append(names, string(kind), "SHA256:"+base64.RawStdEncoding.EncodeToString(sum[:]))
		}
		k.seen[path] = true
		k.addNamed(path, "ssh", "SSH key", names)
	}
}

// openSSHPublic is the public key in a private key file of OpenSSH. It is in clear there, also with a passphrase.
func openSSHPublic(b []byte) []byte {
	b, ok := bytes.CutPrefix(b, []byte("openssh-key-v1\x00"))
	for range 3 { // the cipher, the key derivation and its options
		if ok {
			_, b, ok = sshCut(b)
		}
	}
	if !ok || len(b) < 4 {
		return nil
	}
	blob, _, _ := sshCut(b[4:]) // after the count of keys
	return blob
}

// gpg lists the public keys whose secret part is there. `gpg --list-secret-keys` would leave a gpg-agent running.
func (k *keyFinds) gpg() {
	dir := filepath.Join(k.home, ".gnupg")
	files, _ := filepath.Glob(filepath.Join(dir, "private-keys-v1.d/*.key"))
	if len(files) == 0 {
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, "gpg", "--homedir", dir, "--batch", "--no-autostart", "--no-auto-check-trustdb", "--with-colons", "--with-keygrip", "--list-keys")
	text, _ := cmd.Output()
	id, name, has := "", "", false
	end := func() {
		if id != "" && has {
			k.add(dir, "gpg", "GPG key", name, id)
		}
	}
	for l := range strings.Lines(string(text)) {
		f := strings.Split(strings.TrimSpace(l), ":")
		if len(f) < 10 {
			continue
		}
		switch f[0] {
		case "pub":
			end()
			id, name, has = f[4], "", false
		case "grp":
			has = has || slices.Contains(files, filepath.Join(dir, "private-keys-v1.d", f[9]+".key"))
		case "uid":
			name = cmp.Or(name, strings.ReplaceAll(f[9], `\x3a`, ":"))
		}
	}
	end()
}

func sections(b []byte) (names []string) {
	for _, m := range keySection.FindAllSubmatch(b, -1) {
		names = append(names, string(m[1]))
	}
	return names
}

// hostOf is the host of an address, "" for what is not surely one.
func hostOf(s string) string {
	if !strings.Contains(s, "://") {
		s = "https://" + s
	}
	u, err := url.Parse(s)
	if err != nil || strings.Contains(u.Path, "@") || !keyDomain.MatchString(u.Host) {
		return ""
	}
	return u.Host
}

func hostService(hosts []string) string {
	service := ""
	for _, h := range hosts {
		s := map[string]string{"github.com": "github", "gist.github.com": "github", "gitlab.com": "gitlab", "huggingface.co": "huggingface"}[h]
		if s == "" || service != "" && s != service {
			return ""
		}
		service = s
	}
	return service
}

// known reads the files that have one place and one form.
func (k *keyFinds) known() {
	at := func(rel string, fn func(path string, b []byte)) {
		path := filepath.Join(k.home, rel)
		if b := k.read(path); len(b) > 0 && !k.seen[path] {
			k.seen[path] = true
			fn(path, b)
		}
	}
	for _, rel := range []string{".bashrc", ".bash_profile", ".bash_aliases", ".profile", ".zshrc", ".zshenv", ".zprofile", ".config/fish/config.fish", ".env"} {
		at(rel, k.variables)
	}
	envs, _ := filepath.Glob(filepath.Join(k.home, ".config", "*.env"))
	for _, f := range envs {
		at(filepath.Join(".config", filepath.Base(f)), k.variables)
	}
	at(".netrc", func(path string, b []byte) {
		words, hosts := strings.Fields(string(b)), []string{}
		if !slices.Contains(words, "password") {
			return
		}
		for i, w := range words[:len(words)-1] {
			if h := words[i+1]; w == "machine" && keyDomain.MatchString(h) {
				hosts = append(hosts, h)
			}
		}
		k.add(path, hostService(hosts), "Logins", hosts...)
	})
	at(".git-credentials", func(path string, b []byte) {
		hosts := []string{}
		for l := range strings.Lines(string(b)) {
			if l = strings.TrimSpace(l); strings.Contains(l, "://") {
				if h := hostOf(l); h != "" {
					hosts = append(hosts, h)
				}
			}
		}
		k.add(path, hostService(hosts), "Git logins", hosts...)
	})
	at(".npmrc", func(path string, b []byte) {
		hosts, has := []string{}, false
		for l := range strings.Lines(string(b)) {
			key, v, ok := strings.Cut(strings.TrimSpace(l), "=")
			key, v = strings.TrimSpace(key), strings.TrimSpace(v)
			if place, name, scoped := strings.Cut(key, "/:"); ok && v != "" && !strings.HasPrefix(v, "$") {
				if !scoped {
					place, name = "", key
				}
				if slices.Contains([]string{"_authToken", "_auth", "_password"}, name) {
					has = true
					if h := hostOf(strings.TrimPrefix(place, "//")); h != "" {
						hosts = append(hosts, h)
					}
				}
			}
		}
		if has {
			k.add(path, "npm", "Token", hosts...)
		}
	})
	at(".pypirc", func(path string, b []byte) {
		if bytes.Contains(b, []byte("password")) {
			k.add(path, "pypi", "Token", slices.DeleteFunc(sections(b), func(s string) bool { return s == "distutils" })...)
		}
	})
	at(".docker/config.json", func(path string, b []byte) {
		var v struct {
			Auths map[string]map[string]any `json:"auths"`
		}
		_ = json.Unmarshal(b, &v)
		hosts := []string{}
		for _, a := range slices.Sorted(maps.Keys(v.Auths)) {
			if h := hostOf(a); h != "" && (isTruthy(v.Auths[a]["auth"]) || isTruthy(v.Auths[a]["identitytoken"])) {
				hosts = append(hosts, h)
			}
		}
		if len(hosts) > 0 {
			k.add(path, "docker", "Logins", hosts...)
		}
	})
	at(".aws/credentials", func(path string, b []byte) {
		if bytes.Contains(b, []byte("aws_secret_access_key")) {
			k.add(path, "aws", "Access keys", sections(b)...)
		}
	})
	at(".kube/config", func(path string, b []byte) {
		if m := kubeNameRe.FindSubmatch(b); m != nil {
			k.add(path, "kubernetes", "Config", string(m[1]))
		} else {
			k.add(path, "kubernetes", "Config")
		}
	})
	at(".config/gh/hosts.yml", func(path string, b []byte) {
		if hosts := []string{}; bytes.Contains(b, []byte("oauth_token")) {
			for _, m := range ghHostRe.FindAllSubmatch(b, -1) {
				if keyDomain.Match(m[1]) {
					hosts = append(hosts, string(m[1]))
				}
			}
			k.add(path, "github", "Login", hosts...)
		}
	})
	at(".config/rclone/rclone.conf", func(path string, b []byte) { k.add(path, "rclone", "Config", sections(b)...) })
	entries, _ := os.ReadDir(filepath.Join(k.home, ".cloudflared"))
	for _, e := range entries {
		at(filepath.Join(".cloudflared", e.Name()), func(path string, b []byte) {
			if hasPrivateKey(b) || bytes.Contains(b, []byte("TUNNEL TOKEN-----")) || bytes.Contains(b, []byte(`"TunnelSecret"`)) {
				k.add(path, "cloudflare", "Tunnel")
			}
		})
	}
}

// varServices are the services that a variable names with its first word; the id is that word in small letters, or the one after ":".
var varServices = func() map[string]string {
	m := map[string]string{}
	for _, w := range strings.Fields(`GITHUB GH:github GITLAB HF:huggingface HUGGINGFACE NPM PYPI TWINE:pypi DOCKER DOCKERHUB:docker CLOUDFLARE CF:cloudflare VERCEL NETLIFY
		SUPABASE FIREBASE STRIPE TELEGRAM DISCORD SLACK TAILSCALE TS:tailscale OPENAI ANTHROPIC GEMINI OPENROUTER DEEPSEEK GROQ MISTRAL ELEVENLABS REPLICATE
		FAL TAVILY BRAVE SENTRY LINEAR NOTION AWS TWILIO`) {
		word, id, _ := strings.Cut(w, ":")
		m[word] = cmp.Or(id, strings.ToLower(word))
	}
	return m
}()

// variables adds the variables of a shell file that look like keys and have a value of their own.
func (k *keyFinds) variables(path string, b []byte) {
	names, service := []string{}, ""
	for l := range strings.Lines(string(b)) {
		m := keyVarRe.FindStringSubmatch(strings.TrimRight(l, "\r\n"))
		if m == nil {
			continue
		}
		name := cmp.Or(m[1], m[2])
		if !keyNameRe.MatchString(name) || strings.Contains(strings.ToUpper(name), "PUBLIC") {
			continue
		}
		if v := strings.Trim(m[3], `"' `); v == "" || v[0] == '$' || v[0] == '`' || v[0] == '#' {
			continue // empty, or it comes from elsewhere
		}
		word, _, _ := strings.Cut(strings.ToUpper(name), "_")
		if s := varServices[word]; len(names) == 0 {
			service = s
		} else if s != service {
			service = ""
		}
		names = append(names, name)
	}
	if len(names) > 0 {
		k.add(path, service, "Variables", names...)
	}
}

func isEnvFile(name string) bool {
	if name != ".env" && !strings.HasPrefix(name, ".env.") {
		return false
	}
	return !slices.Contains([]string{".example", ".sample", ".template", ".dist"}, filepath.Ext(name))
}

// walk looks for key files by name. The home folder gets no search in .env files: hidden folders there belong to programs.
func (k *keyFinds) walk(root string, projects bool) {
	left, reads := keyWalkMax, keyJSONReads
	_ = filepath.WalkDir(root, func(path string, d fs.DirEntry, err error) error {
		if left--; left < 0 {
			return fs.SkipAll
		}
		if err != nil {
			return nil
		}
		rel, _ := filepath.Rel(root, path)
		if d.IsDir() {
			if path != root && (!projects && path == filepath.Join(k.home, "projects") || keySkipped(k.home, path) || iconSkipDirs[d.Name()] && d.Name() != "local" || d.Name() == ".git" || strings.Count(rel, "/") >= keyWalkDepth-1) {
				return fs.SkipDir
			}
			return nil
		}
		if !d.Type().IsRegular() || k.seen[path] || keySkipped(k.home, path) {
			return nil
		}
		add := func(service, what string, names ...string) {
			k.seen[path] = true
			k.add(path, service, what, names...)
		}
		switch ext := strings.ToLower(filepath.Ext(path)); {
		case ext == ".jks" || ext == ".keystore":
			add("android", "Keystore")
		case ext == ".p12" || ext == ".pfx":
			add("", "Certificate")
		case ext == ".pem" || ext == ".p8":
			if hasPrivateKey(k.read(path)) {
				if ext == ".p8" {
					add("apple", "Key file")
				} else {
					add("", "Private key")
				}
			}
		case ext == ".json" && reads > 0 && !strings.HasPrefix(rel, "."):
			if st, err := d.Info(); err != nil || st.Size() > keyJSONMax {
				return nil
			}
			reads--
			b := k.read(path)
			var v struct {
				Type    string `json:"type"`
				Project string `json:"project_id"`
				Key     string `json:"private_key"`
			}
			if bytes.Contains(b, []byte(`"private_key"`)) && json.Unmarshal(b, &v) == nil && v.Type == "service_account" && v.Key != "" {
				add("google", "Service account", v.Project)
			}
		case projects && isEnvFile(d.Name()):
			k.seen[path] = true
			k.variables(path, k.read(path))
		}
		return nil
	})
}
