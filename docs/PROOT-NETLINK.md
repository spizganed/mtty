# Netlink hang under proot (Tailscale, Syncthing)

## Symptom

- Tailscale: at a start, `tailscale status` gives no answer. The log shows `subscriber for magicsock.HomeDERPChanged is slow` every 5 s. A restart of the service fixes it.
- Syncthing: a config change over REST blocks. `/rest/system/status` gives no answer.

## Cause (proven 2026-11-03)

Android lets an app read netlink, but not write to it. The proot of Termux (the `libproot.so` in the APK) tests this at start. Then it fakes every `AF_NETLINK` socket: it puts an `AF_UNIX` socket in its place and answers `bind`, `sendto`, `getsockname` and `recvfrom` itself (`host_blocks_af_netlink` and `fake_netlink_fds` in `src/syscall/enter.c` and `src/tracee/tracee.h` of termux/proot).

proot keeps the list of fake sockets per thread (per tracee). The threads of one process share their file descriptors, but not this list. Go moves a goroutine to another thread between two syscalls. When the `recvfrom` comes from a thread that did not make the socket, proot does not know the socket. The real `recvfrom` goes to the empty `AF_UNIX` socket and blocks for ever.

Go calls netlink for each interface list: `net.Interfaces`, `net.InterfaceAddrs` (`syscall.NetlinkRIB`). Each Go program that lists interfaces can hang: tailscaled, Syncthing, others.

Proof:
- A Go loop of `syscall.NetlinkRIB(RTM_GETADDR)` hangs after 16 to 150 calls in proot, with each set of proot options and with `PROOT_NO_SECCOMP=1`. Outside proot (adb shell) it made 2.5 million calls in 60 s with no hang. `GOMAXPROCS=1` and `GODEBUG=asyncpreemptoff=1` do not help.
- `proot -v 9` shows the hang: thread vpid 5 makes the socket and proot answers its calls (`void`), then thread vpid 1 calls `recvfrom` on it, and proot sends that call to the kernel.
- The goroutine dump (SIGQUIT) of a hung tailscaled: `syscall.Recvfrom` in `syscall.NetlinkRIB(0x16)` from `netmon.getState`.
- Python shows a second effect: `poll` and `epoll` never report a fake netlink socket as readable. The data is in proot, not in the kernel.

Test set (Dev system): a local headscale on 127.0.0.1:38080 as the control server, so tailscaled signs in with no browser. 2 hangs in 24 restarts of tailscaled 1.104.4.

## Fix in the app

- Tailscale: a watchdog in the service command (`Userland.tailscaledCommand`). Every 20 s it runs `tailscale status --json`. After 2 checks with no answer, it ends tailscaled. Services starts it again (restart = true). Tested: a stopped tailscaled ends after 26 s, and no process stays.
- Syncthing: `Services.SYNCTHING_FIX` sets a listen address with a fixed host and turns local discovery off. Then Syncthing does not list the interfaces.

## Real fix: upstream proot

proot must share the fake netlink list between the threads of one process (the tracees that share a file table, `CLONE_FILES`). The project rule says: no own proot build. The text for an issue at termux/proot is below. Filed 2026-11-03: https://github.com/termux/proot/issues/425 (checked with proot 5.1.107.102 and .101). When a fixed proot comes, run `tools/fetch-proot.sh`, test the repro, and the Tailscale watchdog can go.

> **Fake netlink sockets: a recvfrom() from another thread blocks for ever**
>
> **Environment:** proot 5.1.107.102 and 5.1.107.101 (Termux packages), run by a normal Android app (untrusted_app). Android 17 (API 37), Nothing Phone 3a. Ubuntu 26.04 rootfs. The code on master looks the same.
>
> **What happens:** On this host `host_blocks_af_netlink()` is true, so proot replaces `AF_NETLINK` sockets and emulates them. The list `fake_netlink_fds` is per tracee. Threads share the fd table, but a thread does not see a fake socket that another thread opened after the clone. When thread B calls `recvfrom()` on a socket that thread A opened, proot passes the call to the kernel, on the empty replacement socket. It never returns.
>
> Go moves goroutines between threads, so `syscall.NetlinkRIB()` (used by `net.Interfaces()`) hits this often. tailscaled and Syncthing hang this way at random.
>
> **Repro** (Go, `CGO_ENABLED=0`):
> ```go
> package main
> import ("fmt"; "syscall"; "time")
> func main() {
>     for i := 0; ; i++ {
>         done := make(chan struct{})
>         go func() { syscall.NetlinkRIB(syscall.RTM_GETADDR, syscall.AF_UNSPEC); close(done) }()
>         select {
>         case <-done:
>         case <-time.After(4 * time.Second): fmt.Println("hang after", i, "calls"); return
>         }
>     }
> }
> ```
> Under proot it hangs after 20 to 200 calls (5.1.107.102: 29, 41, 187; 5.1.107.101: 51, 196, 20), with and without `PROOT_NO_SECCOMP=1`, and with no extension options. The same static binary outside proot (adb shell) made 2.5 million calls in 60 s.
>
> **`proot -v 9` at the hang:** vpid 5 makes the socket and proot answers its `bind`/`sendto`/`recvfrom` (shown as `void`). Then:
> ```
> vpid 1: sysenter start: recvfrom(0x5, ...)
> vpid 1: sysenter end: recvfrom(0x5, ...)
> ```
> The call from vpid 1 goes to the kernel.
>
> **Suggested fix:** keep the fake netlink state in one structure that all tracees with a shared fd table use (`CLONE_FILES`), and drop it when the last one exits.
