// The model lists of the agents as the app shows them. Pure.

/** The table of `pi --list-models`: a header line, then provider, model, context and more, split by spaces. */
export function parsePiModelTable(text) {
  const rows = text.split('\n').map(l => l.trim().split(/\s+/)).filter(r => r.length >= 3);
  const start = rows.findIndex(r => r[0] === 'provider' && r[1] === 'model');
  return start < 0 ? [] : rows.slice(start + 1).map(([provider, model, context]) => ({ provider, model, context }));
}

/**
 * The model list of an ACP agent names a model "Provider · id" (Hermes). For the app: the id as people say it ("Fable 5.2"),
 * the provider as the group, and "1M context" for a [1m] id. Other names stay as they are, in the group [agent].
 */
export function acpModelLabel(name, agent) {
  const [group, raw] = name.includes(' · ') ? name.split(' · ', 2) : [agent, name];
  const wide = /\[1m\]$/i.test(raw);
  const id = raw.replace(/\[1m\]$/i, '').replace(/-\d{8}$/, '');
  const claude = /^(claude-)?(opus|sonnet|haiku|fable)\b/i.test(id);
  const pretty = !claude ? id : id.replace(/^claude-/, '').replace(/-(\d+)[-.](\d+)$/, ' $1.$2').replace(/-(\d+)$/, ' $1').replace(/^./, c => c.toUpperCase());
  return { name: pretty, group, note: wide ? '1M context' : '' };
}
