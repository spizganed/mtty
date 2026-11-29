# metrics: what the phone spends on mtty (CPU, writes, memory, frames, battery)

mttyd keeps one sample a minute for 7 days in `~/.local/share/mtty/metrics/` (on the phone only, never uploaded):

- CPU and disk writes of each group (app, mttyd, sync, chat, service, build, other) and the top processes;
- RAM, swap, load, free flash;
- the event loop delay of mttyd (p50, p99, max), its messages and links;
- from the app: frame times (p50, p95, p99, janky frames, by screen), app memory, battery current, temperature, thermal state, network bytes.

`mtty-metrics [1h|24h|7d] [--json]` prints the summary: the mean, p95 and peak of each number, the top processes, and what grew (the newer half of the range is more than twice the older half). The Metrics page in Tools shows the same as charts. `mtty-svc`-style exit codes: 0, or 3 when mttyd does not answer.

Run it after a change to a background job, a poller or a screen, and before you say a change is done: compare the numbers.
