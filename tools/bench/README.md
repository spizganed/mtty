# Phone benchmarks

Scripts from 2026-10-28. They run on the phone in Termux. The paths in them (`$HOME/.local/share/meowtty/lfm3`, `$HOME/models`) are the phone paths. Change them on another machine.

- `ctxbench.sh`: `llama-bench` for context depth, KV cache type, threads and batch size (LFM3 and the 8B model).
- `shellbench.sh <tree dir>`: shell start, fork and exec, `git status`, `find` and tmux, native against a Debian proot. Run it natively and inside `proot-distro login debian --bind <dir>:/bench`.
- `compare-builds.sh`: the Termux build of llama.cpp against the official Android build on the same models.
- `spec-run.sh` and `spec-prompt.json`: start a server, send one coding prompt twice, print the speed. Used for the thinking on/off test.
- `calc/TASK.md` and `calc/SCORE.md`: the calculator app task for a local model, with the adb steps, and the score sheet.

Rules for model tests on a 12 GB phone:
- Always pass `-c <size>` (and `-np 1`) to `llama serve`. A missing `-c` allocates the full window of the model and Android kills the phone's apps (it happened on 2026-10-28).
- Run long jobs detached (`setsid nohup ... &`) and poll them.
- Turn off battery saver, plug in the charger and close other apps. Results change by 25% with this.
