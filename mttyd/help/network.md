# network: Tailscale, mtty sync, ports

- You have internet access. Ports below 1024 do not work.
- Tailscale (Settings, Servers, Tailscale): the user's devices reach a port of this phone at `http://<name>:<port>`. The name: `tailscale --socket=$HOME/.local/share/tailscale/tailscaled.sock status`. It runs in userspace: other programs reach the tailnet through the SOCKS5 proxy 127.0.0.1:1055.
- `mtty-svc start tailscale` and `mtty-svc stop tailscale` turn the tunnel on and off. You may do it when the task needs it; the chat shows the user a row for it.
- mtty sync (Settings, Files and backup, mtty sync): the sync tool of mtty for repos and agent data. Ports 8390 and 8391 (mtty dev: 18390 and 18391).
- mtty sync runs on Wi-Fi only, unless the user turns on "Use mobile data" on its page.
