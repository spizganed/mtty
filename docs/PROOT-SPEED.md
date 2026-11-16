# proot speed (the fallback engine)

This is a reference of measurements: what proot costs, which tricks help and which alternatives failed. It is for developers who work on the fallback engine. fastroot is the default engine (`tools/fastroot`).
Measured in the Dev app (Ubuntu 26.04, Nothing Phone 3a). Test repo: a shallow clone of `microsoft/vscode` (20 733 files).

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

Decided by the user: no pin by default. meowttyd writes `/usr/local/bin/meowtty-fast <command>`: it runs the command on the core with the highest `cpuinfo_max_freq` (`taskset -c`). meowttyd uses it for its own `git status` and `du`, and the agent notes tell agents to use it for one-thread file work. `meowtty-fast du -s .`: 5.1 s against 15 s.

## git

meowttyd sets `core.untrackedCache=true` in the global git config (keeps a value the user chose). `git status`: 6.6 s to 4.5 s.

Tried with no clear gain: `index.threads=1`, `core.checkStat=minimal`, `feature.manyFiles`, `core.preloadIndex=false` (slower: 10.5 s). The fsmonitor daemon of git 2.53 says "not supported on this platform".

## Not measured

npm install and a Gradle build: the Dev Ubuntu has no npm. Bench scripts: `pbench.sh` style loops with `date +%s.%N`, and `run-as` with `$EPOCHREALTIME` for the runs without proot.

## Alternatives to proot

| Option | Result |
|---|---|
| User namespaces, `unshare`, `bwrap` | Not available. `unshare -U` gives `Invalid argument` outside proot. Inside proot, `unshare` and `bwrap` are fake. |
| AVF (Android Virtualization Framework) | Not available on the Nothing Phone 3a. The permission `MANAGE_VIRTUAL_MACHINE` is `signature\|development`, so `pm grant` can give it. But the phone has no hypervisor support: no `/dev/kvm`, empty `ro.boot.hypervisor.*`, no AVF feature. Only Nothing can enable it. |
| QEMU in the app | No KVM for an app. Much slower than proot. Not tested. |
| proroot v1.2.8 (`coderredlab/proroot`) | Fast. Fails on Ubuntu 26.04 and on static Go programs. See below. |

Was: proroot (closed source, a patch table per glibc). It was 10 times faster than proot on `du`, but it fails on Ubuntu 26.04 and on static Go programs. Is: fastroot, our own (`tools/fastroot`), the default engine.
