# proot speed

Measured on 2026-11-03 in the Dev app (Ubuntu 26.04, Nothing Phone 3a). Test repo: a shallow clone of `microsoft/vscode` (20 733 files).

## The cost of proot

Each system call with a path stops in the tracer (proot). Calls on many files are slow.

| Job | Without proot (run-as) | In proot |
|---|---|---|
| `find . -type f` | 0.15 s | 7.5 s |
| `du -s .` | 0.13 s | 15 to 16 s |
| `cp -r src` (5 k files) and `rm -rf` | 1.0 s | 37 to 42 s |

- Our proot build (netlink fix) and the stock Termux proot give the same times.
- `PROOT_NO_SECCOMP=1` makes it slower (`du` 20 s). Seccomp is on in the app.
- The flags `--sysvipc` and `-L` cost nothing. `--link2symlink` is necessary: Debian and Ubuntu packages use hard links.
- Bulk data is fast: write 200 MB in 0.5 s, read it in 0.1 s.

## One CPU core

Most of the cost is the wake-up between the program and the tracer on two cores. On one core, the calls are 4 to 5 times faster.

| `du -s .` | Time |
|---|---|
| all cores (`taskset ff`) | 15.9 s |
| cpu7, the fastest core (`taskset 80`) | 3.2 s |
| cpu6 or cpu4 | 5.0 s |
| cpu0 (small core) | 9.9 s |
| cpu6 and cpu7 (`c0`) | 7.9 s |

`taskset 80` inside the guest gives the same gain (3.7 s): proot needs no change. The price is parallel work:

| Job | All cores | cpu7 only |
|---|---|---|
| `git status` | 3.5 s | 2.3 s |
| `xz -T8` of 150 MB | 22 s | 76 s |

Decided (user, 2026-11-03): no pin by default. agentd writes `/usr/local/bin/meowtty-fast <command>`: it runs the command on the core with the highest `cpuinfo_max_freq` (`taskset -c`). agentd uses it for its own `git status` and `du`, and the agent notes tell agents to use it for one-thread file work. `meowtty-fast du -s .`: 5.1 s against 15 s.

## git

agentd sets `core.untrackedCache=true` in the global git config (keeps a value the user chose). `git status`: 6.6 s to 4.5 s.

Tried with no clear gain: `index.threads=1`, `core.checkStat=minimal`, `feature.manyFiles`, `core.preloadIndex=false` (slower: 10.5 s). The fsmonitor daemon of git 2.53 says "not supported on this platform".

## Not measured

npm install and a Gradle build: the Dev Ubuntu has no npm. Bench scripts: `pbench.sh` style loops with `date +%s.%N`, and `run-as` with `$EPOCHREALTIME` for the runs without proot.

## Alternatives to proot (2026-11-04)

| Option | Result |
|---|---|
| User namespaces, `unshare`, `bwrap` | Not available. `unshare -U` gives `Invalid argument` outside proot. Inside proot, `unshare` and `bwrap` are fake. |
| AVF (Android Virtualization Framework) | Not available on the Nothing Phone 3a. The permission `MANAGE_VIRTUAL_MACHINE` is `signature\|development`, so `pm grant` can give it. But the phone has no hypervisor support: no `/dev/kvm`, empty `ro.boot.hypervisor.*`, no AVF feature. Only Nothing can enable it. |
| QEMU in the app | No KVM for an app. Much slower than proot. Not tested. |
| proroot v1.2.8 (`coderredlab/proroot`) | Fast. Fails on Ubuntu 26.04 and on static Go programs. See below. |

## proroot test (2026-11-04)

proroot runs programs with `LD_PRELOAD` and patches the syscall sites. It uses no ptrace. The source is closed. The licence allows unmodified binaries inside an app, with attribution. Nobody can modify them.

Test: the Dev app, run with `run-as`, Debian 13 rootfs, `/usr` with 9 275 files. Same tree for all runs.

| Job | proot (our build) | proroot | No proot |
|---|---|---|---|
| `find /usr -type f` | 1819 ms | 84 ms | 56 ms |
| `du -s /usr` | 4634 ms | 96 ms | 58 ms |

- proot with `taskset 80` (cpu7): `du` 921 ms. proroot is still 10 times faster.
- proroot lists all 9 275 files: the result is correct.

Works in proroot (Debian): `git init`, `add` and `status` (300 files), Python 3.13 (threading, sqlite3, ssl), Node 20 (timers, network interface list), `curl` over HTTPS, `ln` (hard links), `/proc/self/exe` and `/proc/self/cwd`, `apt-get update` and `install` of about 200 MB in 24 s.

Fails in proroot:
- **Ubuntu 26.04 (glibc 2.43):** `no offset table for glibc 2.43`, then a segfault (exit 139). proroot has one patch table per glibc version. Debian 13 (glibc 2.41) works.
- **Static Go programs:** the Go binary is a static executable with no interpreter, so it makes raw syscalls. proroot does not translate its paths. Syncthing `serve` fails with `mkdir /tmp/sth: permission denied` (the Android `/tmp`). `go` says `cannot find GOROOT directory: /usr/lib/go-1.24`, although `ls` shows it. `--static-loader` changes nothing. This hits tailscaled too.
- Not tested: the Go netlink loop (`go build` failed), Alpine (musl).

## Plan: our own tool (fastroot)

Decided (user, 2026-11-04): build our own, on the PC first. It must work on Ubuntu 26.04.

- **Dynamic programs:** a fast path. An `LD_PRELOAD` shim translates the paths of the libc functions. At load time it scans libc for `svc #0` and reads `mov x8, #nr` before each one, and rewrites the site to jump to our translator. This needs no per-glibc table.
- **Static programs** (no interpreter in the ELF header): at `exec`, route them to proot (ptrace). Later: patch their syscall sites.
- **Done when** it passes: git, apt install, node, python, Syncthing, tailscaled, the Go netlink loop (`docs/PROOT-NETLINK.md`) and the bench above.
- Licence: AGPL, in this repo.
