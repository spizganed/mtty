// A pi extension of MeowTTY. It runs inside the pi TUI process, so the terminal tab and the chat view share one session.
// It sends the agent events to meowttyd as JSON lines on a unix socket and takes prompts, abort requests and thinking levels back.
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";
import { connect } from "node:net";

// The tools of pi start programs with this env. A nested pi with this extension must not reach the socket of this window.
// A /reload loads this file again: the socket path stays on globalThis.
const g = globalThis as { meowttyPiSock?: string };
const SOCKET = (g.meowttyPiSock ??= process.env.MEOWTTY_PI_SOCK);
delete process.env.MEOWTTY_PI_SOCK;
delete process.env.MEOWTTY_STATUS;

export default function (pi: ExtensionAPI) {
  if (!SOCKET) return;
  const socket = connect(SOCKET);
  socket.on("error", () => {});
  socket.unref(); // an open socket must not keep pi alive after it ends
  const send = (o: unknown) => { if (!socket.destroyed) socket.write(JSON.stringify(o) + "\n"); };

  let ctx: { abort(): void; getContextUsage(): unknown } | undefined;
  // The thinking level goes to meowttyd on each change and with each event, so the app can show it.
  pi.on("thinking_level_select", async event => { send({ t: "thinking", level: event.level }); });
  pi.on("session_start", async (_e, c) => { ctx = c; send({ t: "start" }); send({ t: "thinking", level: pi.getThinkingLevel() }); });
  for (const name of ["agent_start", "agent_end", "message_end", "tool_execution_start", "tool_execution_end"] as const) {
    pi.on(name, async (event, c) => { ctx = c; send({ t: name, event, context: c.getContextUsage(), model: c.model && { id: c.model.id, name: c.model.name }, thinking: pi.getThinkingLevel() }); });
  }
  pi.on("message_update", async (event, c) => {
    ctx = c;
    const ame = (event as any)?.assistantMessageEvent;
    if (ame?.type === "thinking_delta" && typeof ame.delta === "string" && ame.delta) {
      send({ t: "delta", kind: "thinking", delta: ame.delta, context: c.getContextUsage(), model: c.model && { id: c.model.id, name: c.model.name }, thinking: pi.getThinkingLevel() });
    }
    if (ame?.type === "text_delta" && typeof ame.delta === "string" && ame.delta) {
      send({ t: "delta", delta: ame.delta, context: c.getContextUsage(), model: c.model && { id: c.model.id, name: c.model.name }, thinking: pi.getThinkingLevel() });
    }
  });

  let buffer = "";
  socket.on("data", chunk => {
    buffer += chunk;
    for (let i; (i = buffer.indexOf("\n")) >= 0;) {
      const line = buffer.slice(0, i);
      buffer = buffer.slice(i + 1);
      try {
        const m = JSON.parse(line);
        // Idle: no deliverAs starts the turn now. omp queues an explicit "followUp" even when idle, and waits.
        // Working: "followUp" waits for the end of the turn, as a message typed in the TUI does.
        if (m.t === "prompt") pi.sendUserMessage(m.text, ctx && !ctx.isIdle() ? { deliverAs: "followUp" } : undefined);
        if (m.t === "abort") ctx?.abort();
        if (m.t === "thinking") pi.setThinkingLevel(m.level);
      } catch {}
    }
  });
}
