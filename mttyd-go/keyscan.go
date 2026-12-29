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
	"strconv"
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
	keyNameRe  = regexp.MustCompile(`(?i)(?:KEY|KEY_ID|TOKEN|SECRET|PASS|PASSWORD|PASSWD|PASSPHRASE|CREDENTIALS?|PAT|DSN|DATABASE_URL|WEBHOOK|WEBHOOK_URL)$`)
	keyDomain  = regexp.MustCompile(`^(?:localhost|(?:[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?\.)+[A-Za-z0-9-]+)(?::[0-9]{1,5})?$`)
	keySection = regexp.MustCompile(`(?m)^\s*\[([^\]\r\n]{1,64})\]\s*$`)
	ghHostRe   = regexp.MustCompile(`(?m)^([A-Za-z0-9.-]+):\s*$`)
	kubeNameRe = regexp.MustCompile(`(?m)^current-context:\s*"?([^\s"]+)"?\s*$`)
	wranglerRe = regexp.MustCompile(`(?m)^\s*(?:oauth_token|refresh_token)\s*=\s*["']?[^\s"'#]+`)
	flyTokenRe = regexp.MustCompile(`(?m)^\s*access_token\s*:\s*["']?[^\s"'#]+`)
	stripeRe   = regexp.MustCompile(`(?m)^\s*(?:test|live)_mode_api_key\s*=\s*["']?[^\s"'#]+`)
	keyDirRe   = regexp.MustCompile(`(?i)[-_.](?:keys?|release|signing|secrets?)$`)
	phoneRe    = regexp.MustCompile(`(?i)(?:phone|android|pixel|termux|mtty|mobile|iphone|ipad)`)
)

func (k *keyFinds) add(path, service, what string, names ...string) {
	k.addRow(path, service, what, "", "", "", slices.DeleteFunc(names, func(n string) bool { return keyValueRe.MatchString(n) }))
}

func (k *keyFinds) addTitled(path, service, what, title, detail, icon string, names ...string) {
	k.addRow(path, service, what, title, detail, icon, slices.DeleteFunc(names, func(n string) bool { return keyValueRe.MatchString(n) }))
}

// addNamed is for names that are public for sure, such as a fingerprint.
func (k *keyFinds) addNamed(path, service, what string, names []string) {
	k.addRow(path, service, what, "", "", "", names)
}

func (k *keyFinds) addRow(path, service, what, title, detail, icon string, names []string) {
	list := []string{}
	for _, n := range names {
		if n = strings.TrimSpace(n); n != "" && len(n) <= 100 && !slices.Contains(list, n) && len(list) < keyNamesMax {
			list = append(list, n)
		}
	}
	if keyValueRe.MatchString(detail) {
		detail = ""
	}
	if title == "" {
		title = cmp.Or(what, filepath.Base(path))
	}
	if icon == "" {
		icon = serviceIcon(service)
	}
	k.rows = append(k.rows, Msg{
		"path": path, "service": service, "what": what, "names": list,
		"title": title, "detail": strings.TrimSpace(detail), "icon": icon,
	})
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
	k.disambiguate()
	return Msg{"t": "keys-scan", "found": k.rows[:min(len(k.rows), keyRowsMax)]}
}

// disambiguate ensures no two rows share the same visible title and detail.
func (k *keyFinds) disambiguate() {
	counts := map[string]int{}
	keyOf := func(r Msg) string { return r.Str("title") + "\x00" + r.Str("detail") }
	for _, r := range k.rows {
		counts[keyOf(r)]++
	}
	for _, r := range k.rows {
		if counts[keyOf(r)] < 2 {
			continue
		}
		rel, err := filepath.Rel(k.home, r.Str("path"))
		if err != nil || rel == "." {
			continue
		}
		rel = strings.TrimPrefix(rel, "projects/")
		if d := r.Str("detail"); d == "" {
			r["detail"] = rel
		} else if !strings.Contains(d, rel) {
			r["detail"] = rel
		}
	}
}

func joinNames(names []string, limit int) string {
	clean := []string{}
	for _, n := range names {
		if n = strings.TrimSpace(n); n != "" && !keyValueRe.MatchString(n) && !slices.Contains(clean, n) {
			clean = append(clean, n)
		}
	}
	if len(clean) == 0 {
		return ""
	}
	if len(clean) <= limit {
		return strings.Join(clean, ", ")
	}
	return strings.Join(clean[:limit], ", ") + " +" + strconv.Itoa(len(clean)-limit)
}

func (k *keyFinds) projectOf(path string) string {
	rel, err := filepath.Rel(k.home, path)
	if err != nil {
		return ""
	}
	if rest, ok := strings.CutPrefix(rel, "projects/"); ok {
		proj, _, _ := strings.Cut(rest, "/")
		return proj
	}
	if strings.HasPrefix(rel, ".android/") {
		return "all projects" // the one that the Android tools use when a project has none
	}
	if rest, ok := strings.CutPrefix(rel, ".config/"); ok { // a folder of the user for the keys of one project
		if dir, _, in := strings.Cut(rest, "/"); in {
			return keyDirRe.ReplaceAllString(dir, "")
		}
	}
	return ""
}

func (k *keyFinds) projectOrBase(path string) string {
	if p := k.projectOf(path); p != "" {
		return p
	}
	return filepath.Base(path)
}

func serviceIcon(service string) string {
	switch service {
	case "github", "gitlab", "huggingface", "npm", "pypi", "docker", "cloudflare",
		"vercel", "netlify", "supabase", "firebase", "stripe", "telegram", "discord",
		"tailscale", "openai", "gemini", "google", "googlecloud", "googlecolab",
		"openrouter", "deepseek", "mistral", "xai", "perplexity", "elevenlabs",
		"replicate", "brave", "sentry", "linear", "notion", "wireguard", "apple",
		"kubernetes", "android", "rclone", "terraform":
		return service
	case "anthropic":
		return "claude"
	case "signing":
		return "android"
	case "slack":
		return "chat"
	case "groq":
		return "bolt"
	case "fal":
		return "image"
	case "tavily":
		return "search"
	case "sendgrid":
		return "mail"
	case "aws", "heroku":
		return "cloud"
	case "twilio":
		return "phone"
	case "gpg":
		return "gnuprivacyguard"
	case "fly":
		return "flydotio"
	case "ssh":
		return "computer"
	default:
		return "key"
	}
}

func serviceLabel(service string) string {
	labels := map[string]string{
		"github": "GitHub", "gitlab": "GitLab", "huggingface": "Hugging Face", "npm": "npm",
		"pypi": "PyPI", "docker": "Docker", "cloudflare": "Cloudflare", "vercel": "Vercel",
		"netlify": "Netlify", "supabase": "Supabase", "firebase": "Firebase", "stripe": "Stripe",
		"telegram": "Telegram", "discord": "Discord", "slack": "Slack", "tailscale": "Tailscale",
		"openai": "OpenAI", "anthropic": "Anthropic", "gemini": "Gemini", "google": "Google",
		"googlecloud": "Google Cloud", "openrouter": "OpenRouter", "deepseek": "DeepSeek",
		"groq": "Groq", "mistral": "Mistral", "xai": "xAI", "perplexity": "Perplexity",
		"elevenlabs": "ElevenLabs", "replicate": "Replicate", "fal": "fal", "tavily": "Tavily",
		"brave": "Brave", "sentry": "Sentry", "linear": "Linear", "notion": "Notion",
		"sendgrid": "SendGrid", "aws": "AWS", "twilio": "Twilio", "fly": "Fly.io",
		"heroku": "Heroku", "terraform": "Terraform",
	}
	return labels[service]
}

// sshConfigHosts maps resolved IdentityFile paths to the non-wildcard Host names in ~/.ssh/config.
func (k *keyFinds) sshConfigHosts() map[string][]string {
	out := map[string][]string{}
	b := k.read(filepath.Join(k.home, ".ssh", "config"))
	if len(b) == 0 {
		return out
	}
	var hosts []string
	for l := range strings.Lines(string(b)) {
		line := strings.TrimSpace(l)
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		key, val, ok := cutSSHDirective(line)
		if !ok {
			continue
		}
		switch strings.ToLower(key) {
		case "host":
			hosts = nil
			for _, h := range strings.Fields(val) {
				if !strings.ContainsAny(h, "*?!") && !keyValueRe.MatchString(h) {
					hosts = append(hosts, h)
				}
			}
		case "identityfile":
			if len(hosts) == 0 {
				continue
			}
			p := strings.Trim(val, `"'`)
			switch {
			case strings.HasPrefix(p, "~/"):
				p = filepath.Join(k.home, p[2:])
			case strings.HasPrefix(p, "%d/"):
				p = filepath.Join(k.home, p[3:])
			case !filepath.IsAbs(p):
				p = filepath.Join(k.home, p)
			}
			p = filepath.Clean(p)
			for _, h := range hosts {
				if !slices.Contains(out[p], h) {
					out[p] = append(out[p], h)
				}
			}
		}
	}
	return out
}

func cutSSHDirective(line string) (string, string, bool) {
	i := strings.IndexAny(line, " \t=")
	if i <= 0 {
		return "", "", false
	}
	return line[:i], strings.TrimSpace(strings.TrimPrefix(strings.TrimSpace(line[i:]), "=")), true
}

func unescapeKeyring(s string) string {
	var b strings.Builder
	b.Grow(len(s))
	for i := 0; i < len(s); i++ {
		if s[i] == '_' && i+2 < len(s) {
			if v, err := strconv.ParseUint(s[i+1:i+3], 16, 8); err == nil {
				b.WriteByte(byte(v))
				i += 2
				continue
			}
		}
		b.WriteByte(s[i])
	}
	return b.String()
}

func hasPrivateKey(b []byte) bool { return bytes.Contains(b, []byte("PRIVATE KEY-----")) }

func (k *keyFinds) ssh() {
	dir := filepath.Join(k.home, ".ssh")
	entries, _ := os.ReadDir(dir)
	byPath := k.sshConfigHosts()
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
		hosts := byPath[filepath.Clean(path)]
		base := e.Name()
		title, detail, icon := "SSH key", cmp.Or(joinNames(hosts, 3), comment), "computer"
		if strings.Contains(strings.ToLower(base), "colab") || strings.Contains(strings.ToLower(comment), "colab") {
			title, icon = "Google Colab", "googlecolab"
			if detail == "" {
				detail = strings.TrimLeft(strings.TrimPrefix(strings.ToLower(base), "colab"), "_-")
			}
		} else if phoneRe.MatchString(base + " " + detail) {
			icon = "phone"
		}
		k.seen[path] = true
		k.addRow(path, "ssh", "SSH key", title, detail, icon, names)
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
			k.addTitled(dir, "gpg", "GPG key", "GPG key", name, "gnuprivacyguard", name, id)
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
		s := map[string]string{
			"github.com": "github", "gist.github.com": "github", "gitlab.com": "gitlab",
			"huggingface.co": "huggingface", "api.heroku.com": "heroku", "git.heroku.com": "heroku",
		}[h]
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
		svc := hostService(hosts)
		title, icon := "Logins", "login"
		if lbl := serviceLabel(svc); lbl != "" {
			title, icon = lbl+" login", serviceIcon(svc)
		}
		k.addTitled(path, svc, "Logins", title, joinNames(hosts, 3), icon, hosts...)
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
		svc := hostService(hosts)
		title, icon := "Git logins", "login"
		if lbl := serviceLabel(svc); lbl != "" {
			title, icon = lbl+" git login", serviceIcon(svc)
		}
		k.addTitled(path, svc, "Git logins", title, joinNames(hosts, 3), icon, hosts...)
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
			k.addTitled(path, "npm", "Token", "npm token", joinNames(hosts, 3), "npm", hosts...)
		}
	})
	at(".pypirc", func(path string, b []byte) {
		if bytes.Contains(b, []byte("password")) {
			secs := slices.DeleteFunc(sections(b), func(s string) bool { return s == "distutils" })
			k.addTitled(path, "pypi", "Token", "PyPI token", joinNames(secs, 3), "pypi", secs...)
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
			k.addTitled(path, "docker", "Logins", "Docker login", joinNames(hosts, 3), "docker", hosts...)
		}
	})
	at(".aws/credentials", func(path string, b []byte) {
		if bytes.Contains(b, []byte("aws_secret_access_key")) {
			secs := sections(b)
			k.addTitled(path, "aws", "Access keys", "AWS access keys", joinNames(secs, 3), "cloud", secs...)
		}
	})
	at(".kube/config", func(path string, b []byte) {
		if m := kubeNameRe.FindSubmatch(b); m != nil {
			ctx := string(m[1])
			k.addTitled(path, "kubernetes", "Config", "Kubernetes config", ctx, "kubernetes", ctx)
		} else {
			k.addTitled(path, "kubernetes", "Config", "Kubernetes config", "", "kubernetes")
		}
	})
	at(".config/gh/hosts.yml", func(path string, b []byte) {
		if hosts := []string{}; bytes.Contains(b, []byte("oauth_token")) {
			for _, m := range ghHostRe.FindAllSubmatch(b, -1) {
				if keyDomain.Match(m[1]) {
					hosts = append(hosts, string(m[1]))
				}
			}
			k.addTitled(path, "github", "Login", "GitHub login", joinNames(hosts, 3), "github", hosts...)
		}
	})
	at(".config/rclone/rclone.conf", func(path string, b []byte) {
		secs := sections(b)
		k.addTitled(path, "rclone", "Config", "rclone", joinNames(secs, 3), "rclone", secs...)
	})
	for _, rel := range []string{
		".config/.wrangler/config/default.toml", ".wrangler/config/default.toml", ".config/wrangler/config/default.toml",
		".wrangler/default.toml", ".config/wrangler/default.toml",
	} {
		at(rel, func(path string, b []byte) {
			if wranglerRe.Match(b) {
				k.addTitled(path, "cloudflare", "Wrangler login", "Cloudflare login", "Wrangler", "cloudflare")
			}
		})
	}
	at(".local/share/python_keyring/keyring_pass.cfg", func(path string, b []byte) {
		services := []string{}
		for _, s := range sections(b) {
			if u := strings.TrimSpace(unescapeKeyring(s)); u != "" && u != "keyring-setting" {
				services = append(services, u)
			}
		}
		if len(services) > 0 {
			k.addTitled(path, "", "Python keyring", "Python keyring", joinNames(services, 3), "key", services...)
		}
	})
	for _, rel := range []string{".local/share/com.vercel.cli/auth.json", ".config/com.vercel.cli/auth.json"} {
		at(rel, func(path string, b []byte) {
			var v struct {
				Token string `json:"token"`
			}
			if json.Unmarshal(b, &v) == nil && strings.TrimSpace(v.Token) != "" {
				k.addTitled(path, "vercel", "Login", "Vercel login", "", "vercel")
			}
		})
	}
	at(".config/netlify/config.json", func(path string, b []byte) {
		var v struct {
			Users map[string]struct {
				Auth struct {
					Token string `json:"token"`
				} `json:"auth"`
			} `json:"users"`
		}
		if json.Unmarshal(b, &v) == nil {
			for _, u := range v.Users {
				if strings.TrimSpace(u.Auth.Token) != "" {
					k.addTitled(path, "netlify", "Login", "Netlify login", "", "netlify")
					return
				}
			}
		}
	})
	for _, rel := range []string{".supabase/access-token", ".config/supabase/access-token"} {
		at(rel, func(path string, b []byte) {
			if len(bytes.TrimSpace(b)) > 0 {
				k.addTitled(path, "supabase", "Access token", "Supabase CLI", "", "supabase")
			}
		})
	}
	at(".fly/config.yml", func(path string, b []byte) {
		if flyTokenRe.Match(b) {
			k.addTitled(path, "fly", "Login", "Fly.io login", "", "flydotio")
		}
	})
	at(".config/configstore/firebase-tools.json", func(path string, b []byte) {
		var v struct {
			Tokens struct {
				Refresh string `json:"refresh_token"`
				Access  string `json:"access_token"`
			} `json:"tokens"`
			User struct {
				Email string `json:"email"`
			} `json:"user"`
		}
		if json.Unmarshal(b, &v) == nil && (strings.TrimSpace(v.Tokens.Refresh) != "" || strings.TrimSpace(v.Tokens.Access) != "") {
			k.addTitled(path, "firebase", "Login", "Firebase login", v.User.Email, "firebase", v.User.Email)
		}
	})
	at(".config/stripe/config.toml", func(path string, b []byte) {
		if stripeRe.Match(b) {
			secs := sections(b)
			k.addTitled(path, "stripe", "CLI config", "Stripe CLI", joinNames(secs, 3), "stripe", secs...)
		}
	})
	at(".terraform.d/credentials.tfrc.json", func(path string, b []byte) {
		var v struct {
			Credentials map[string]struct {
				Token string `json:"token"`
			} `json:"credentials"`
		}
		if json.Unmarshal(b, &v) == nil {
			hosts := []string{}
			for _, h := range slices.Sorted(maps.Keys(v.Credentials)) {
				if strings.TrimSpace(v.Credentials[h].Token) != "" {
					if d := hostOf(h); d != "" {
						hosts = append(hosts, d)
					}
				}
			}
			if len(hosts) > 0 {
				k.addTitled(path, "terraform", "Credentials", "Terraform login", joinNames(hosts, 3), "terraform", hosts...)
			}
		}
	})
	for _, rel := range []string{".config/tailscale/tailscaled.state", ".local/share/tailscale/tailscaled.state"} {
		at(rel, func(path string, b []byte) {
			if bytes.Contains(b, []byte("_current-profile")) || bytes.Contains(b, []byte("MachineKey")) {
				k.addTitled(path, "tailscale", "State", "Tailscale login", "", "tailscale")
			}
		})
	}
	at(".config/gcloud/application_default_credentials.json", func(path string, b []byte) {
		var v struct {
			Refresh string `json:"refresh_token"`
			Key     string `json:"private_key"`
			Quota   string `json:"quota_project_id"`
			Project string `json:"project_id"`
		}
		if json.Unmarshal(b, &v) == nil && (strings.TrimSpace(v.Refresh) != "" || strings.TrimSpace(v.Key) != "") {
			proj := cmp.Or(v.Quota, v.Project)
			k.addTitled(path, "googlecloud", "Credentials", "Google Cloud ADC", proj, "googlecloud", proj)
		}
	})
	at(".config/gcloud/credentials.db", func(path string, b []byte) {
		if bytes.HasPrefix(b, []byte("SQLite format 3")) {
			k.addTitled(path, "googlecloud", "Credentials", "Google Cloud login", "", "googlecloud")
		}
	})
	entries, _ := os.ReadDir(filepath.Join(k.home, ".cloudflared"))
	for _, e := range entries {
		at(filepath.Join(".cloudflared", e.Name()), func(path string, b []byte) {
			if hasPrivateKey(b) || bytes.Contains(b, []byte("TUNNEL TOKEN-----")) || bytes.Contains(b, []byte(`"TunnelSecret"`)) {
				stem := strings.TrimSuffix(e.Name(), filepath.Ext(e.Name()))
				k.addTitled(path, "cloudflare", "Tunnel", "Cloudflare tunnel", stem, "cloudflare")
			}
		})
	}
}

// varServices are the services that a variable names with its first word; the id is that word in small letters, or the one after ":".
var varServices = func() map[string]string {
	m := map[string]string{}
	for _, w := range strings.Fields(`GITHUB GH:github GITLAB HF:huggingface HUGGINGFACE NPM PYPI TWINE:pypi DOCKER DOCKERHUB:docker CLOUDFLARE CF:cloudflare VERCEL NETLIFY
		SUPABASE FIREBASE STRIPE TELEGRAM DISCORD SLACK TAILSCALE TS:tailscale OPENAI ANTHROPIC GEMINI GOOGLE GCLOUD:googlecloud OPENROUTER DEEPSEEK GROQ MISTRAL XAI PERPLEXITY
		ELEVENLABS REPLICATE FAL TAVILY BRAVE SENTRY LINEAR NOTION SENDGRID AWS TWILIO FLY HEROKU TERRAFORM TF:terraform`) {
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
		base := filepath.Base(path)
		devVars := base == ".dev.vars" || strings.HasPrefix(base, ".dev.vars.")
		title := "Env variables"
		if lbl := serviceLabel(service); lbl != "" {
			title = lbl + " variables"
		} else if devVars {
			title = "Wrangler variables"
		}
		icon := serviceIcon(service)
		if service == "" && devVars {
			icon = "cloudflare"
		}
		k.addTitled(path, service, "Variables", title, k.projectOrBase(path), icon, names...)
	}
}

func isEnvFile(name string) bool {
	ok := name == ".env" || strings.HasPrefix(name, ".env.") || name == ".dev.vars" || strings.HasPrefix(name, ".dev.vars.")
	if !ok {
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
		add := func(service, what, title, detail, icon string, names ...string) {
			k.seen[path] = true
			k.addTitled(path, service, what, title, detail, icon, names...)
		}
		switch ext := strings.ToLower(filepath.Ext(path)); {
		case ext == ".jks" || ext == ".keystore":
			title := "App signing key"
			if strings.Contains(strings.ToLower(d.Name()), "debug") {
				title = "Android debug key"
			}
			add("android", "Keystore", title, k.projectOrBase(path), "android")
		case ext == ".p12" || ext == ".pfx":
			add("", "Certificate", "TLS certificate", k.projectOrBase(path), "certificate")
		case ext == ".pem" || ext == ".p8":
			if hasPrivateKey(k.read(path)) {
				if ext == ".p8" {
					add("apple", "Key file", "Apple signing key", k.projectOrBase(path), "apple")
				} else {
					add("", "Private key", "Private key", k.projectOrBase(path), "key")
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
				add("google", "Service account", "Google service account", cmp.Or(v.Project, k.projectOrBase(path)), "googlecloud", v.Project)
			}
		case projects && isEnvFile(d.Name()):
			k.seen[path] = true
			k.variables(path, k.read(path))
		}
		return nil
	})
}
