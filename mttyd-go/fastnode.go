package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"time"
)

// A faster node. Ubuntu and Debian build node without a startup snapshot: `node -e 0` takes 500 ms here, the official build
// 150 ms, and agents start node often. mttyd puts the official build of the same major version (so native addons still work)
// into /usr/local/lib/mtty-node-<version>, with a link in /usr/local/bin, which comes first in PATH. The node of the
// distribution stays: its npm needs it, and without the link all is as before.

const (
	nodeLib    = "/usr/local/lib"
	nodePrefix = "mtty-node-"
	nodeLink   = "/usr/local/bin/node"
	systemNode = "/usr/bin/node"
	nodeDist   = "https://nodejs.org/dist/"
	nodeLook   = 7 * 24 * time.Hour
)

func nodeRun(ctx context.Context, name string, args ...string) (string, error) {
	if name == "curl" { // a dead link must not hold the job
		args = append([]string{"-fsSL", "--connect-timeout", "15", "--speed-limit", "1000", "--speed-time", "60"}, args...)
	}
	out, err := exec.CommandContext(ctx, name, args...).Output()
	var bad *exec.ExitError
	if errors.As(err, &bad) {
		err = fmt.Errorf("%s: %s", filepath.Base(name), ssHead(strings.TrimSpace(string(bad.Stderr)), 200))
	}
	return string(out), err
}

// newestNode is the newest release of a major version in the index of nodejs.org, the newest first.
func newestNode(index []byte, major string) string {
	var list []struct {
		Version string `json:"version"`
	}
	_ = json.Unmarshal(index, &list)
	for _, r := range list {
		if strings.HasPrefix(r.Version, "v"+major+".") && !strings.ContainsAny(r.Version, "/ ") {
			return r.Version
		}
	}
	return ""
}

func nodeSum(sums, file string) string {
	for _, l := range strings.Split(sums, "\n") {
		if f := strings.Fields(l); len(f) == 2 && f[1] == file {
			return f[0]
		}
	}
	return ""
}

// ensureFastNode installs the official node, and looks for a newer one each week. The file `fastnode` holds the version in
// place and the stamp of the system node. The next start tries again after an error.
func (h *Hub) ensureFastNode(ctx context.Context) error {
	st, err := os.Stat(systemNode)
	if err != nil {
		return nil // no node here
	}
	mark := filepath.Join(h.configDir, "fastnode")
	stamp := fmt.Sprintf("%d:%d:%d", st.ModTime().Unix(), st.ModTime().Nanosecond(), st.Size())
	b, _ := os.ReadFile(mark)
	have, haveStamp, _ := strings.Cut(strings.TrimSpace(string(b)), "\n")
	if have != "" && !pathExists(filepath.Join(nodeLib, nodePrefix+have, "bin/node")) {
		have = ""
	}
	ms, err := os.Stat(mark)
	fresh := err == nil && have != "" && time.Since(ms.ModTime()) < nodeLook
	if fresh && haveStamp == stamp {
		return nil
	}
	keep := func(version string) error { return writeAtomicFile(mark, []byte(version+"\n"+stamp+"\n"), 0o600) }
	// The system node says if it lacks the snapshot, and if nodejs.org builds for this CPU.
	probe, err := nodeRun(ctx, systemNode, "-p", "process.config.variables.node_use_node_snapshot === false && ['arm64', 'x64'].includes(process.arch) ? process.versions.node.split('.')[0] + ' ' + process.arch : ''")
	if err != nil {
		return err
	}
	major, arch, ok := strings.Cut(strings.TrimSpace(probe), " ")
	if !ok {
		return nil
	}
	if fresh && strings.HasPrefix(have, "v"+major+".") {
		return keep(have)
	}
	index, err := nodeRun(ctx, "curl", nodeDist+"index.json")
	if err != nil {
		return err
	}
	version := newestNode([]byte(index), major)
	if version == "" {
		return fmt.Errorf("no node %s on nodejs.org", major)
	}
	if version == have {
		return keep(version)
	}
	top := "node-" + version + "-linux-" + arch
	file := top + ".tar.xz"
	sums, err := nodeRun(ctx, "curl", nodeDist+version+"/SHASUMS256.txt")
	if err != nil {
		return err
	}
	sum := nodeSum(sums, file)
	if sum == "" {
		return fmt.Errorf("no checksum for %s", file)
	}
	next, err := os.MkdirTemp(nodeLib, nodePrefix+"new-")
	if err != nil {
		return err
	}
	defer os.RemoveAll(next)
	tar := filepath.Join(next, file)
	if _, err := nodeRun(ctx, "curl", "-o", tar, nodeDist+version+"/"+file); err != nil {
		return err
	}
	if got, err := nodeRun(ctx, "sha256sum", tar); err != nil || !strings.HasPrefix(got, sum+" ") {
		return fmt.Errorf("the checksum of %s does not match", file)
	}
	// The program and its headers (node-gyp needs them). npm comes from the system.
	if _, err := nodeRun(ctx, "tar", "-xJf", tar, "-C", next, "--strip-components=1", top+"/bin/node", top+"/include"); err != nil {
		return err
	}
	_ = os.Remove(tar)
	if _, err := nodeRun(ctx, filepath.Join(next, "bin/node"), "-e", "0"); err != nil {
		return err
	}
	dir := filepath.Join(nodeLib, nodePrefix+version)
	if err := errors.Join(os.Chmod(next, 0o755), os.RemoveAll(dir), os.Rename(next, dir), os.MkdirAll(filepath.Dir(nodeLink), 0o755)); err != nil {
		return err
	}
	old, _ := os.Readlink(nodeLink)
	tmp := nodeLink + ".mtty-tmp"
	_ = os.Remove(tmp)
	// One rename: `node` always names a program.
	if err := errors.Join(os.Symlink(filepath.Join(dir, "bin/node"), tmp), os.Rename(tmp, nodeLink), keep(version)); err != nil {
		return err
	}
	// The one before stays: a program that runs from it can start itself again.
	folders, _ := filepath.Glob(filepath.Join(nodeLib, nodePrefix+"v*"))
	for _, d := range folders {
		if d != dir && !strings.HasPrefix(old, d+"/") {
			_ = os.RemoveAll(d)
		}
	}
	return nil
}
