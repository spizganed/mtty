#!/usr/bin/env python3
"""Writes app/src/main/assets/licenses.txt: the licence texts of all code of others that the APK ships.
Run it (python3 -I tools/licenses.py) after a change of a Go module, a Gradle library, libghostty-vt or the X server.
Sources: the Go modules on the disk, the X.Org archives that packages/xvfb/build-android.sh pins, the list below.
Needs go and the network."""
import collections, glob, hashlib, io, os, re, subprocess, tarfile, tempfile, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = f"{ROOT}/app/src/main/assets/licenses.txt"
texts = collections.OrderedDict()  # text -> names
seen = {}


def add(name, text):
    text = re.sub(r"[ \t]+\n", "\n", text.replace("\r\n", "\n").replace("\f", "\n")).strip()
    key = re.sub(r"\s+", " ", text)
    text = seen.setdefault(key, text)
    names = texts.setdefault(text, [])
    if name not in names:
        names.append(name)


def get(url):
    # creativecommons.org refuses the name of Python.
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "curl/8"}), timeout=120) as r:
        return r.read()


APACHE = get("https://www.apache.org/licenses/LICENSE-2.0.txt").decode()

# The app: the Gradle libraries of releaseRuntimeClasspath.
for n in ("AndroidX and Jetpack Compose (The Android Open Source Project)", "Compose Multiplatform, Kotlin and kotlinx (JetBrains)",
          "Material Icons (Google)", "Guava ListenableFuture (Google)", "OkHttp and Okio (Square)",
          "Highlights (SnipMeDev)", "multiplatform-markdown-renderer (Mike Penz)", "ZXing (ZXing authors)", "mtty-term, sidepod and Doosha (spizganed)"):
    add(n, APACHE)
raw = "https://raw.githubusercontent.com"
add("BouncyCastle (The Legion of the Bouncy Castle)", get(f"{raw}/bcgit/bc-java/main/LICENSE.md").decode())
add("Lobe Icons (LobeHub)", get(f"{raw}/lobehub/lobe-icons/master/LICENSE").decode())
add("Simple Icons 16.42.0 (simple-icons, CC0 1.0)", get(f"{raw}/spdx/license-list-data/main/text/CC0-1.0.txt").decode())
add("sherpa-onnx (k2-fsa)", APACHE)
add("TinyASR and tinylid (dkaraush / TelegramMessenger), GPL-3.0-or-later with app store exception",
    get(f"{raw}/dkaraush/tinyasr/8bdecc4d2bdd3eb53f3c7961372f8b102ea86dd0/LICENSE").decode() + "\n\n" +
    get(f"{raw}/dkaraush/tinyasr/8bdecc4d2bdd3eb53f3c7961372f8b102ea86dd0/LICENSE-EXCEPTION.md").decode())
add("Silero VAD (Silero Team)", get(f"{raw}/snakers4/silero-vad/master/LICENSE").decode())
add("ONNX Runtime (Microsoft)", get(f"{raw}/microsoft/onnxruntime/main/LICENSE").decode())
add("libghostty-vt (Ghostty)", get(f"{raw}/ghostty-org/ghostty/main/LICENSE").decode())
add("musl libc", get("https://raw.githubusercontent.com/kraj/musl/master/COPYRIGHT").decode())
add("mtty-xvfb (spizganed)", open(f"{ROOT}/packages/xvfb/LICENSE").read())
# The page for the browser of a PC.
add("SolidJS (Ryan Carniato)", open(f"{ROOT}/web/node_modules/solid-js/LICENSE").read())
add("xterm.js", open(f"{ROOT}/web/node_modules/@xterm/xterm/LICENSE").read())
add("Marked (Christopher Jeffrey, MarkedJS)", open(f"{ROOT}/web/node_modules/marked/LICENSE").read())
add("phonon-tts, the engine of Phonon, and its voices (Gradium), MIT or Apache-2.0", APACHE)
add("Phonon 40M (Gradium), the voice models of all languages but English, downloaded on demand, CC BY-NC 4.0", get("https://creativecommons.org/licenses/by-nc/4.0/legalcode.txt").decode())
add("Rust crates in the engine of phonon-tts", open(f"{ROOT}/web/node_modules/phonon-tts/THIRD_PARTY_LICENSES.md").read())
add("Unicode Character Database (BoxTable.kt)", get("https://www.unicode.org/license.txt").decode("utf-8-sig"))

# The X server: the archives of its build script, with their pinned hashes.
build = open(f"{ROOT}/packages/xvfb/build-android.sh").read()
for name, url, sha in re.findall(r"^fetch (\S+) (\S+) ([0-9a-f]{64})", build, re.M):
    data = get(url.replace("$X", "https://www.x.org/releases/individual"))
    assert hashlib.sha256(data).hexdigest() == sha, name
    with tarfile.open(fileobj=io.BytesIO(data)) as t:
        found = [m for m in t.getmembers() if m.isfile() and m.name.count("/") == 1 and re.match(r"(COPYING|LICENSE)", os.path.basename(m.name))]
        for m in found:
            add(name, t.extractfile(m).read().decode("utf-8", "replace"))
        if name == "libdrm":  # no licence file: the text is the first comment of its header
            head = next(m for m in t.getmembers() if m.name.endswith("/xf86drm.h"))
            text = t.extractfile(head).read().decode()
            add(name, text[text.index("Copyright"):text.index("*/", text.index("Copyright"))].replace("\n * ", "\n").replace("\n *", "\n"))
        elif not found:
            print("no licence file:", name)


def go_modules(folder):
    """Go itself, and every module that the phone binary of `folder` is built from."""
    env = {**os.environ, "CGO_ENABLED": "0", "GOOS": "linux", "GOARCH": "arm64"}
    out = subprocess.run(["go", "list", "-C", folder, "-deps", "-f", "{{with .Module}}{{if not .Main}}{{.Path}} {{.Dir}}{{end}}{{end}}", "."], check=True, capture_output=True, text=True, env=env).stdout
    add("Go (The Go Authors)", get(f"{raw}/golang/go/master/LICENSE").decode())
    for line in sorted(set(filter(None, out.splitlines()))):
        name, where = line.split(" ", 1)
        files = [f for f in sorted(glob.glob(where + "/*")) if os.path.isfile(f) and re.match(r"(LICEN[SC]E|COPYING|NOTICE)", os.path.basename(f), re.I)]
        for f in files:
            add(f"{name} (Go)", open(f, errors="replace").read())
        if not files:
            print("no licence file:", name)


go_modules(f"{ROOT}/mttyd-go")
with open(OUT, "w") as f:
    f.write("mtty ships code of these projects. Each block names the projects, then the licence text.\n")
    for text, names in texts.items():
        f.write("\n" + "=" * 60 + "\n" + ", ".join(names) + "\n" + "=" * 60 + "\n\n" + text + "\n")
print(OUT, os.path.getsize(OUT), "bytes,", len(texts), "texts")
