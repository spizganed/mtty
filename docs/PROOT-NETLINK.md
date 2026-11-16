# Netlink hang under proot (Tailscale, Syncthing)

This is a reference for a proot bug and our fix: the symptom, the cause and the patch that ships in the app. It is for developers who touch the fallback engine. fastroot has its own fake netlink socket (`tools/fastroot/docs/ARCHITECTURE.md`).

## Symptom

- Tailscale: at a start, `tailscale status` gives no answer. The log shows `subscriber for magicsock.HomeDERPChanged is slow` every 5 s. A restart of the service fixes it.
- Syncthing: a config change over REST blocks. `/rest/system/status` gives no answer.

## Cause

Android lets an app read netlink, but not write to it. The proot of Termux (the `libproot.so` in the APK) tests this at start. Then it fakes every `AF_NETLINK` socket: it puts an `AF_UNIX` socket in its place and answers `bind`, `sendto`, `getsockname` and `recvfrom` itself (`host_blocks_af_netlink` and `fake_netlink_fds` in `src/syscall/enter.c` and `src/tracee/tracee.h` of termux/proot).

proot keeps the list of fake sockets per thread (per tracee). The threads of one process share their file descriptors, but not this list. Go moves a goroutine to another thread between two syscalls. When the `recvfrom` comes from a thread that did not make the socket, proot does not know the socket. The real `recvfrom` goes to the empty `AF_UNIX` socket and blocks for ever.

Go calls netlink for each interface list: `net.Interfaces`, `net.InterfaceAddrs` (`syscall.NetlinkRIB`). Each Go program that lists interfaces can hang: tailscaled, Syncthing, others.

Proof:
- A Go loop of `syscall.NetlinkRIB(RTM_GETADDR)` hangs after 16 to 150 calls in proot, with each set of proot options and with `PROOT_NO_SECCOMP=1`. Outside proot (adb shell) it made 2.5 million calls in 60 s with no hang. `GOMAXPROCS=1` and `GODEBUG=asyncpreemptoff=1` do not help.
- `proot -v 9` shows the hang: thread vpid 5 makes the socket and proot answers its calls (`void`), then thread vpid 1 calls `recvfrom` on it, and proot sends that call to the kernel.
- The goroutine dump (SIGQUIT) of a hung tailscaled: `syscall.Recvfrom` in `syscall.NetlinkRIB(0x16)` from `netmon.getState`.
- Python shows a second effect: `poll` and `epoll` never report a fake netlink socket as readable. The data is in proot, not in the kernel.

Test set (Dev system): a local headscale on 127.0.0.1:38080 as the control server, so tailscaled signs in with no browser. 2 hangs in 24 restarts of tailscaled 1.104.4.

Under fastroot (the default engine) fastroot fakes NETLINK_ROUTE itself (`tools/fastroot/docs/ARCHITECTURE.md`). The fixes below apply to proot systems.

## Fix in the app

- Tailscale: a watchdog in the service command (`Userland.tailscaledCommand`). Every 20 s it runs `tailscale status --json`. After 2 checks with no answer, it ends tailscaled. Services starts it again (restart = true). Tested: a stopped tailscaled ends after 26 s, and no process stays.
- Syncthing: `SYNCTHING_FIX` in `Services.kt` sets a listen address with a fixed host and turns local discovery off. Then Syncthing does not list the interfaces.

## Real fix: upstream proot

Fixed in our proot fork. Pull request upstream: https://github.com/termux/proot/pull/426 (issue https://github.com/termux/proot/issues/425, which holds the full report and the Go repro). The fake netlink sockets now live in a table that follows the fd table: shared with `CLONE_FILES`, copied on fork, unshared on execve.

The app ships this fix now. `tools/fetch-proot.sh` takes proot and its loader from a release of `github.com/spizganed/proot` (branch `meowtty`). Its workflow "MeowTTY build" builds proot as the Termux package does (NDK, bionic, libandroid-shmem, unbundled loader), and each release names its source commit (GPL-2). libtalloc and libandroid-shmem still come from Termux.

When upstream merges the fix: take proot from Termux again in `tools/fetch-proot.sh`, test the repro, and then the Tailscale watchdog and the Syncthing setting can go.

Tests of the NDK build in the Dev app: the Go repro ran 60 s with no hang; the regression test of the PR passed; tailscaled answered 24 of 24 starts.
