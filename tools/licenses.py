#!/usr/bin/env python3
"""Writes app/src/main/assets/licenses.txt: the licence texts of all code of others that the APK ships.
Run it (python3 -I tools/licenses.py) after a change of a crate, a Gradle library, libghostty-vt or the X server.
Sources: cargo metadata and the crates on the disk, the X.Org archives that packages/xvfb/build-android.sh pins, the list below.
Needs cargo and the network."""
import collections, glob, hashlib, io, json, os, re, subprocess, tarfile, tempfile, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = f"{ROOT}/app/src/main/assets/licenses.txt"
CARGO = os.path.expanduser("~/.cargo/bin/cargo")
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
    with urllib.request.urlopen(url, timeout=120) as r:
        return r.read()


APACHE = get("https://www.apache.org/licenses/LICENSE-2.0.txt").decode()

# The app: the Gradle libraries of releaseRuntimeClasspath.
for n in ("AndroidX and Jetpack Compose (The Android Open Source Project)", "Compose Multiplatform, Kotlin and kotlinx (JetBrains)",
          "Material Icons (Google)", "Guava ListenableFuture (Google)", "Haze (Chris Banes)", "OkHttp and Okio (Square)",
          "Highlights (SnipMeDev)", "multiplatform-markdown-renderer (Mike Penz)", "mtty-term, fastroot and mtty sync (spizganed)"):
    add(n, APACHE)
raw = "https://raw.githubusercontent.com"
add("Lobe Icons (LobeHub)", get(f"{raw}/lobehub/lobe-icons/master/LICENSE").decode())
add("libghostty-vt (Ghostty)", get(f"{raw}/ghostty-org/ghostty/main/LICENSE").decode())
add("musl libc", get("https://raw.githubusercontent.com/kraj/musl/master/COPYRIGHT").decode())
add("mtty-xvfb (spizganed)", open(f"{ROOT}/packages/xvfb/LICENSE").read())
add("Cascadia Mono (Microsoft)", open(f"{ROOT}/app/src/main/assets/fonts/CascadiaMono-OFL.txt").read())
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



def crates(manifest, root):
    """Every crate that the phone binary of the package `root` is built from."""
    meta = json.loads(subprocess.run([CARGO, "metadata", "--format-version", "1", "--filter-platform", "aarch64-unknown-linux-musl",
                                      "--manifest-path", manifest], check=True, capture_output=True).stdout)
    packages = {p["id"]: p for p in meta["packages"]}
    deps = {n["id"]: n["dependencies"] for n in meta["resolve"]["nodes"]}
    todo, done = [i for i, p in packages.items() if p["name"] == root], set()
    assert todo, root
    while todo:
        i = todo.pop()
        if i not in done:
            done.add(i)
            todo += deps[i]
    for p in sorted((packages[i] for i in done if packages[i]["source"]), key=lambda p: p["name"]):
        files = [f for f in sorted(glob.glob(os.path.dirname(p["manifest_path"]) + "/*")) if os.path.isfile(f) and re.match(r"(LICEN[SC]E|COPYING|NOTICE|UNLICENSE)", os.path.basename(f), re.I)]
        for f in files:
            add(f"{p['name']} (Rust)", open(f, errors="replace").read())
        if not files:
            print("no licence file:", p["name"], p["license"])


crates(f"{ROOT}/mttyd-rs/Cargo.toml", "mttyd")
# mtty sync is a binary of its own repo, at the tag that tools/fetch-mtty-sync.sh fetches.
tag = re.search(r"^TAG=(\S+)", open(f"{ROOT}/tools/fetch-mtty-sync.sh").read(), re.M)[1]
with tempfile.TemporaryDirectory() as d:
    subprocess.run(["git", "clone", "-q", "--depth", "1", "--branch", tag, "https://github.com/spizganed/mtty-sync", d], check=True)
    crates(f"{d}/Cargo.toml", "mtty-sync")

with open(OUT, "w") as f:
    f.write("mtty ships code of these projects. Each block names the projects, then the licence text.\n")
    for text, names in texts.items():
        f.write("\n" + "=" * 60 + "\n" + ", ".join(names) + "\n" + "=" * 60 + "\n\n" + text + "\n")
print(OUT, os.path.getsize(OUT), "bytes,", len(texts), "texts")
