# Netlink hang under proot (Tailscale, Syncthing)

A proot bug and our fix, for developers who touch the fallback engine. fastroot, the default engine, fakes NETLINK_ROUTE itself (`tools/fastroot/docs/ARCHITECTURE.md`); the text below applies to proot systems.

## Symptom

- Tailscale: at a start, `tailscale status` gives no answer. The log shows `subscriber for magicsock.HomeDERPChanged is slow` every 5 s. A restart of the service fixes it.
- Syncthing: a config change over REST blocks. `/rest/system/status` gives no answer.

## Cause

Android lets an app read netlink, but not write to it. The proot of Termux (the `libproot.so` in the APK) tests this at start. Then it fakes every `AF_NETLINK` socket: it puts an `AF_UNIX` socket in its place and answers `bind`, `sendto`, `getsockname` and `recvfrom` itself (`host_blocks_af_netlink` and `fake_netlink_fds` in `src/syscall/enter.c` and `src/tracee/tracee.h` of termux/proot).

proot keeps the list of fake sockets per thread (per tracee). The threads of one process share their file descriptors, but not this list. Go moves a goroutine to another thread between two syscalls. When the `recvfrom` comes from a thread that did not make the socket, proot does not know the socket. The real `recvfrom` goes to the empty `AF_UNIX` socket and blocks for ever.

Go calls netlink for each interface list (`net.Interfaces`, `syscall.NetlinkRIB`), so each Go program that lists interfaces can hang (tailscaled, Syncthing). Repro: a Go loop of `syscall.NetlinkRIB(RTM_GETADDR)` hangs after 16 to 150 calls in proot (also with `PROOT_NO_SECCOMP=1`), and not outside proot. `proot -v 9` shows thread vpid 5 making the socket and thread vpid 1 calling `recvfrom` on it. Also, `poll` and `epoll` never report a fake netlink socket as readable. Test set: a local headscale on 127.0.0.1:38080 as control server (tailscaled hung 2 times in 24 restarts).

## Fix in the app

- Tailscale: a watchdog in the service command (`Userland.tailscaledCommand`). Every 20 s it runs `tailscale status --json`. After 2 checks with no answer, it ends tailscaled. Services starts it again (restart = true). Tested: a stopped tailscaled ends after 26 s, and no process stays.
- Syncthing: `SYNCTHING_FIX` in `Services.kt` sets a listen address with a fixed host and turns local discovery off. Then Syncthing does not list the interfaces.

## Real fix: upstream proot

Fixed in our proot fork. Upstream: pull request https://github.com/termux/proot/pull/426, issue https://github.com/termux/proot/issues/425 (full report and Go repro). The fake netlink sockets now live in a table that follows the fd table: shared with `CLONE_FILES`, copied on fork, unshared on execve.

The app ships this fix now. `tools/fetch-proot.sh` takes proot and its loader from a release of `github.com/spizganed/proot` (branch `meowtty`). Its workflow "MeowTTY build" builds proot as the Termux package does (NDK, bionic, libandroid-shmem, unbundled loader), and each release names its source commit (GPL-2). libtalloc and libandroid-shmem still come from Termux.

When upstream merges the fix: take proot from Termux again in `tools/fetch-proot.sh`, test the repro, and then the Tailscale watchdog and the Syncthing setting can go.

