# network: Tailscale, Syncthing, mtty sync, ports

- You have internet access. Ports below 1024 do not work.
- Tailscale (Settings, Servers, Tailscale): the user's devices reach a port of this phone at `http://<name>:<port>`. The name: `tailscale --socket=$HOME/.local/share/tailscale/tailscaled.sock status`. It runs in userspace: other programs reach the tailnet through the SOCKS5 proxy 127.0.0.1:1055.
- Syncthing (mtty app only): syncs folders with the user's other machines. Its web page: 127.0.0.1:18384.
- mtty sync (Settings, mtty sync): the sync tool of mtty for repos and agent data. Ports 8390 and 8391 (mtty dev: 18390 and 18391).
- Syncthing and mtty sync run on Wi-Fi only, unless the user turns on "Use mobile data" on their pages.
