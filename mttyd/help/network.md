# network: Tailscale, ports

- You have internet access. Ports below 1024 do not work.
- Tailscale (`Settings, Tunnels`): the user's devices reach a port of this phone at `http://<name>:<port>`. The name: `tailscale --socket=$HOME/.local/share/tailscale/tailscaled.sock status`. It runs in userspace: other programs reach the tailnet through the SOCKS5 proxy 127.0.0.1:1055.
- `mtty-svc start tailscale` and `mtty-svc stop tailscale` turn the tunnel on and off. You may do it when the task needs it; the chat shows the user a row for it.
- mtty Remote (`Settings, mtty Remote`): browser access on port `7777` (dev `17777`), plus a portless address over Tailscale (`tailscale serve` on port 80).
