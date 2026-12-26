"""Writes the pp block into AGENTS.md and CLAUDE.md of the current folder. Run it again to update the block."""
import os
import re

BEGIN, END = "<!-- agentADB: begin -->", "<!-- agentADB: end -->"
BLOCK = f"""{BEGIN}
## Android UI checks

To run, tap or check an app on the phone, use `pp`. Run `pp` alone for the commands. Set `PP_PKG` to the app id. Send known steps in one call with `pp run <<'EOF'`, one step per line (`tap "Settings"`, `wait "Look"`, `texts`): it stops at the first failure and shows the screen. `tap` waits for its label, so put no `sleep` between steps. Use `pp texts` and `pp audit` before `pp shot`. Run `pp display hidden` first: the user keeps the phone, and it works while the phone is locked. Run `pp display off` when you finish.
{END}
"""

for name in ("AGENTS.md", "CLAUDE.md"):
    text = open(name).read() if os.path.exists(name) else ""
    if BEGIN in text:
        text = re.sub(re.escape(BEGIN) + r".*?" + re.escape(END) + r"\n?", lambda _: BLOCK, text, flags=re.S)
    else:
        text = text.rstrip("\n") + ("\n\n" if text else "") + BLOCK
    open(name, "w").write(text)
    print("wrote", name)
