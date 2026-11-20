// The card of a permission request that Claude Code sends to the hook bridge (hook.mjs). Pure functions: tests run them on recorded payloads.

const suggestionLabel = u => {
  if (u.type === 'addRules') return `always allow ${(u.rules || []).map(r => r.ruleContent ? `${r.toolName}(${r.ruleContent})` : r.toolName).join(', ')}`;
  if (u.type === 'addDirectories') return `always allow access to ${(u.directories || []).join(', ')}`;
  if (u.type === 'setMode') return `switch to ${u.mode} mode`;
  return u.type;
};

// The card of a request: the question, what the tool will do, and the options. `choices` maps an option to its answer.
export function permissionCard(req) {
  const i = req.input || {};
  // The questions of Claude Code: the app shows a form and sends the answers back as `answers` (question -> label, labels joined by a comma, or typed text).
  if (req.tool === 'AskUserQuestion' && Array.isArray(i.questions)) {
    const form = i.questions.map(q => ({ question: String(q.question || ''), header: String(q.header || ''), multi: !!q.multiSelect,
      options: (q.options || []).map(o => ({ label: String(o.label || ''), description: String(o.description || '') })) }));
    return { prompt: { kind: 'form', question: '', detail: '', options: [], selected: 0, form }, choices: [] };
  }
  // A plan to approve (ExitPlanMode of Claude Code, the plan of Antigravity): the card shows the start of the plan, not its JSON.
  if (req.tool === 'ExitPlanMode' && typeof i.plan === 'string') {
    const choices = [{ label: 'Yes', answer: { behavior: 'allow' } },
      ...(req.suggestions || []).map(u => ({ label: `Yes, ${suggestionLabel(u)}`, answer: { behavior: 'allow', updatedPermissions: [u] } })),
      { label: 'No, keep planning', answer: { behavior: 'deny' } }];
    const detail = i.plan.split('\n').map(l => l.replace(/^#+\s*/, '').trim()).filter(Boolean).join('\n').slice(0, 800);
    return { prompt: { kind: 'permission', question: 'Start with this plan?', detail, options: choices.map(c => c.label), selected: 0 }, choices };
  }
  const detail = (i.command ?? i.file_path ?? i.url ?? i.pattern ?? JSON.stringify(i)).toString().slice(0, 800);
  const choices = [{ label: 'Yes', answer: { behavior: 'allow' } },
    ...req.suggestions.map(u => ({ label: `Yes, ${suggestionLabel(u)}`, answer: { behavior: 'allow', updatedPermissions: [u] } })),
    { label: 'No', answer: { behavior: 'deny' } }];
  // An ACP agent names the call by its command (Antigravity): the description then repeats the command. Was: "date / date" (T-26).
  const about = i.description && String(i.description).trim() !== detail.trim() ? i.description : null;
  return { prompt: { kind: 'permission', question: `Allow ${req.tool}?`, detail: [about, detail].filter(Boolean).join('\n'), options: choices.map(c => c.label), selected: 0 }, choices };
}

