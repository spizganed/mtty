// A pi extension of Purrminal. It runs inside the pi TUI process, so the terminal tab and the chat view share one session.
// It sends the agent events to agentd as JSON lines on a unix socket and takes prompts and abort requests back.
import type { ExtensionAPI } from "@mariozechner/pi-coding-agent";
import { connect } from "node:net";

const SOCKET = process.env.PURRMINAL_PI_SOCK;

export default function (pi: ExtensionAPI) {
  if (!SOCKET) return;
  const socket = connect(SOCKET);
  socket.on("error", () => {});
  socket.unref(); // an open socket must not keep pi alive after it ends
  const send = (o: unknown) => { if (!socket.destroyed) socket.write(JSON.stringify(o) + "\n"); };

  let ctx: { abort(): void; getContextUsage(): unknown } | undefined;
  pi.on("session_start", async (_e, c) => { ctx = c; send({ t: "start" }); });
  for (const name of ["agent_start", "agent_end", "message_end", "tool_execution_start", "tool_execution_end"] as const) {
    pi.on(name, async (event, c) => { ctx = c; send({ t: name, event, context: c.getContextUsage(), model: c.model && { id: c.model.id, name: c.model.name } }); });
  }

  let buffer = "";
  socket.on("data", chunk => {
    buffer += chunk;
    for (let i; (i = buffer.indexOf("\n")) >= 0;) {
      const line = buffer.slice(0, i);
      buffer = buffer.slice(i + 1);
      try {
        const m = JSON.parse(line);
        if (m.t === "prompt") pi.sendUserMessage(m.text, { deliverAs: "followUp" });
        if (m.t === "abort") ctx?.abort();
      } catch {}
    }
  });
}
