# browser: web pages that need scripts

`mtty-browser` is headless Chromium.
- Run `mtty-browser install` once (about 150 MB).
- `mtty-browser text <url>`: the text of the page after its scripts ran.
- `mtty-browser shot <url> <file.png>`: a screenshot. Show it with `![page](file.png)`.
- Claude Code and the ACP agents (Antigravity, Grok, Cursor, Hermes, DeepSeek) also get it as browser tools (Playwright MCP, the server `browser`) in chat-only sessions that start after the install. The switch `Browser` in Settings, Agent tools, turns it off.
- A browser refuses root: for other browsers, use `mtty-as-user <program>`.
