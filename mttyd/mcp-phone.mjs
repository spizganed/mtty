// The phone as MCP tools: `mtty-api mcp` runs this server on stdio (MCP 2025-06-18, JSON-RPC lines). Each tool is one
// call of mtty-api. mttyd gives the server to each agent that takes MCP servers (see `phoneMcp` in server.js).
// The app shows the name of the agent (from `initialize`) and the chat when a tool asks the user or reads the location.

/** The tools: name, description, input schema, and the mtty-api call (command and text) for the arguments. */
export const TOOLS = [
  {
    name: 'clipboard_get', description: 'Read the text on the Android clipboard of the phone. Android allows it only while the mtty app is in front.',
    inputSchema: { type: 'object', properties: {} }, call: () => ['clipboard-get', ''],
  },
  {
    name: 'clipboard_set', description: 'Put text on the Android clipboard of the phone, so the user can paste it into another app.',
    inputSchema: { type: 'object', properties: { text: { type: 'string', description: 'The text to copy' } }, required: ['text'] },
    call: a => ['clipboard-set', String(a.text ?? '')],
  },
  {
    name: 'notify', description: 'Post a notification on the phone. Use it to tell the user that a long job ended or needs them.',
    inputSchema: { type: 'object', properties: { title: { type: 'string', description: 'One short line' }, text: { type: 'string', description: 'More detail (optional)' } }, required: ['title'] },
    call: a => ['notify', `${String(a.title ?? '').replace(/\n/g, ' ')}\n${String(a.text ?? '')}`],
  },
  {
    name: 'toast', description: 'Show a short message at the bottom of the phone screen for a few seconds.',
    inputSchema: { type: 'object', properties: { text: { type: 'string' } }, required: ['text'] }, call: a => ['toast', String(a.text ?? '')],
  },
  {
    name: 'ask_user',
    description: 'Ask the user a question in a phone notification and wait up to 5 minutes for the answer. kind "confirm" gives yes or no, "choice" one of 1 to 3 options, "text" a typed answer. The notification shows your agent name and chat. An error means no answer.',
    inputSchema: {
      type: 'object',
      properties: {
        question: { type: 'string' },
        kind: { type: 'string', enum: ['confirm', 'choice', 'text'], description: 'confirm by default' },
        options: { type: 'array', items: { type: 'string' }, maxItems: 3, description: 'The options for kind "choice"' },
      },
      required: ['question'],
    },
    call: a => ['dialog', JSON.stringify({ kind: a.kind || 'confirm', question: String(a.question ?? ''), options: (a.options || []).map(String).slice(0, 3) })],
  },
  {
    name: 'location', description: 'Get the location of the phone as JSON: latitude, longitude, accuracy in m, altitude, provider, time. The user sees a notification that your agent read it. Needs the Location permission of mtty.',
    inputSchema: { type: 'object', properties: {} }, call: () => ['location', ''],
  },
  {
    name: 'battery', description: 'Get the battery of the phone as JSON: percent, charging, temperature.',
    inputSchema: { type: 'object', properties: {} }, call: () => ['battery', ''],
  },
  {
    name: 'network', description: 'Get the network of the phone as JSON: connected, transport (wifi, cellular, vpn), internet, metered.',
    inputSchema: { type: 'object', properties: {} }, call: () => ['network', ''],
  },
  {
    name: 'share', description: 'Open the Android share sheet for a file of the Linux system (an absolute path) or for a text, so the user can send it to another app.',
    inputSchema: { type: 'object', properties: { path: { type: 'string', description: 'Absolute path of a file' }, text: { type: 'string', description: 'Text to share, when there is no path' } } },
    call: a => (a.path ? ['share', String(a.path)] : ['share-text', String(a.text ?? '')]),
  },
  {
    name: 'open', description: 'Open a link (https:, mailto:, geo: and similar) in the matching app of the phone.',
    inputSchema: { type: 'object', properties: { url: { type: 'string' } }, required: ['url'] }, call: a => ['open', String(a.url ?? '')],
  },
  {
    name: 'delegate',
    description: 'Run another installed CLI coding agent (claude, codex, opencode, antigravity, pi, pimono, hermes) as a tracked subagent of this chat. The user sees it live in mtty with its icon, model, effort and steps.',
    inputSchema: {
      type: 'object',
      properties: {
        harness: { type: 'string', enum: ['claude', 'codex', 'opencode', 'antigravity', 'pi', 'pimono', 'hermes'], description: 'Target CLI harness' },
        prompt: { type: 'string', description: 'Clear task prompt for the delegated agent' },
        role: { type: 'string', description: 'Short 2-5 word title shown in mtty' },
        model: { type: 'string', description: 'Optional model id for the target harness' },
        effort: { type: 'string', description: 'Optional effort/thinking level (low, medium, high, xhigh)' },
        cwd: { type: 'string', description: 'Optional working directory (defaults to session folder)' },
      },
      required: ['harness', 'prompt'],
    },
    call: a => ['delegate', JSON.stringify({
      harness: String(a.harness ?? ''), prompt: String(a.prompt ?? ''),
      ...(a.role ? { role: String(a.role) } : {}),
      ...(a.model ? { model: String(a.model) } : {}),
      ...(a.effort ? { effort: String(a.effort) } : {}),
      ...(a.cwd ? { cwd: String(a.cwd) } : {}),
    })],
  },
];

/** The name of the agent as the user knows it, from the clientInfo name of `initialize`. */
export function agentName(client) {
  const known = { 'claude-code': 'Claude Code', 'codex-mcp-client': 'Codex', codex: 'Codex', opencode: 'OpenCode', 'gemini-cli-mcp-client': 'Gemini', hermes: 'Hermes' };
  const n = String(client || '').trim();
  return known[n.toLowerCase()] || n.slice(0, 40);
}

/**
 * Answers one JSON-RPC message. [api](cmd, text, from) does the mtty-api call and gives {ok, text?, data?, error?}.
 * Returns the answer object, or null for a notification. [state] keeps the agent name between calls.
 */
export async function handle(msg, api, state) {
  const { id, method, params } = msg || {};
  if (id === undefined || id === null) {
    return null; // notifications/initialized and the like need no answer
  }
  const result = r => ({ jsonrpc: '2.0', id, result: r });
  const error = (code, message) => ({ jsonrpc: '2.0', id, error: { code, message } });
  if (method === 'initialize') {
    state.agent = agentName(params?.clientInfo?.name);
    return result({
      protocolVersion: params?.protocolVersion || '2025-06-18',
      capabilities: { tools: {} },
      serverInfo: { name: 'mtty-phone', version: '1' },
      instructions: 'Tools for the Android phone that runs this Linux system (the mtty app).',
    });
  }
  if (method === 'ping') return result({});
  if (method === 'tools/list') return result({ tools: TOOLS.map(({ name, description, inputSchema }) => ({ name, description, inputSchema })) });
  if (method === 'tools/call') {
    const tool = TOOLS.find(t => t.name === params?.name);
    if (!tool) return error(-32602, `Unknown tool: ${params?.name}`);
    const [cmd, text] = tool.call(params?.arguments || {});
    const r = await api(cmd, text, state.agent || '');
    const out = r.ok ? (r.text ?? (r.data ? JSON.stringify(r.data) : 'Done')) : r.error || 'The call failed';
    return result({ content: [{ type: 'text', text: out }], isError: !r.ok });
  }
  return error(-32601, `Unknown method: ${method}`);
}
