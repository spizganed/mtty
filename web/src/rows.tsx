// The rows of a settings group: a switch, a choice of a few, a list to pick from (UiToggleRow, UiChoiceRow, PickListRow in the app).
import { For, Show, createMemo, createSignal } from "solid-js"
import { Button, Dialog, Fold, Icon, Switch } from "./ui"
import { uiTitle } from "./words"
import "./settings.css"

/** A change that waits for the phone. */
export interface Pending { id: number; value: unknown; wait: boolean; timer: number }
const MODELS_SHORT = 12

/** Material Icons Round (Apache 2.0) used in AgentTools.kt and Screens.kt that are not in gen.ts. */
const MAT_ROUND: Record<string, string> = {
  Extension: "M20.5 11H19V7c0-1.1-.9-2-2-2h-4V3.5C13 2.12 11.88 1 10.5 1S8 2.12 8 3.5V5H4c-1.1 0-1.99.9-1.99 2v3.8H3.5c1.49 0 2.7 1.21 2.7 2.7s-1.21 2.7-2.7 2.7H2V20c0 1.1.9 2 2 2h3.8v-1.5c0-1.49 1.21-2.7 2.7-2.7s2.7 1.21 2.7 2.7V22H17c1.1 0 2-.9 2-2v-4h1.5c1.38 0 2.5-1.12 2.5-2.5S21.88 11 20.5 11z",
  Notifications: "M12 22c1.1 0 2-.9 2-2h-4c0 1.1.9 2 2 2zm6-6v-5c0-3.07-1.63-5.64-4.5-6.32V4c0-.83-.67-1.5-1.5-1.5s-1.5.67-1.5 1.5v.68C7.64 5.36 6 7.92 6 11v5l-2 2v1h16v-1l-2-2z",
  ContentPaste: "M19 2h-4.18C14.4.84 13.3 0 12 0S9.6.84 9.18 2H5c-1.1 0-2 .9-2 2v16c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zm-7 0c.55 0 1 .45 1 1s-.45 1-1 1-1-.45-1-1 .45-1 1-1zm6 18H6c-.55 0-1-.45-1-1V5c0-.55.45-1 1-1h1v1c0 1.1.9 2 2 2h6c1.1 0 2-.9 2-2V4h1c.55 0 1 .45 1 1v14c0 .55-.45 1-1 1z",
  BatteryFull: "M15.67 4H14V3c0-.55-.45-1-1-1h-2c-.55 0-1 .45-1 1v1H8.33C7.6 4 7 4.6 7 5.33v15.33C7 21.4 7.6 22 8.33 22h7.33c.74 0 1.34-.6 1.34-1.33V5.33C17 4.6 16.4 4 15.67 4z",
  LocationOn: "M12 2C8.13 2 5 5.13 5 9c0 4.17 4.42 9.92 6.24 12.11.4.48 1.13.48 1.53 0C14.58 18.92 19 13.17 19 9c0-3.87-3.13-7-7-7zm0 9.5c-1.38 0-2.5-1.12-2.5-2.5s1.12-2.5 2.5-2.5 2.5 1.12 2.5 2.5-1.12 2.5-2.5 2.5z",
  Share: "M18 16.08c-.76 0-1.44.3-1.96.77L8.91 12.7c.05-.23.09-.46.09-.7s-.04-.47-.09-.7l7.05-4.11c.54.5 1.25.81 2.04.81 1.66 0 3-1.34 3-3s-1.34-3-3-3-3 1.34-3 3c0 .24.04.47.09.7L8.04 9.81C7.5 9.31 6.79 9 6 9c-1.66 0-3 1.34-3 3s1.34 3 3 3c.79 0 1.5-.31 2.04-.81l7.12 4.16c-.05.21-.08.43-.08.65 0 1.61 1.31 2.92 2.92 2.92s2.92-1.31 2.92-2.92-1.31-2.92-2.92-2.92z",
  TouchApp: "M8.79 9.24V5.5c0-1.38 1.12-2.5 2.5-2.5s2.5 1.12 2.5 2.5v3.74c1.21-.81 2-2.18 2-3.74 0-2.49-2.01-4.5-4.5-4.5s-4.5 2.01-4.5 4.5c0 1.56.79 2.93 2 3.74zm5.5 2.47c-.28-.14-.58-.21-.89-.21h-.61v-6c0-.83-.67-1.5-1.5-1.5s-1.5.67-1.5 1.5v10.74l-3.44-.72c-.37-.08-.76.04-1.03.31-.43.44-.43 1.14 0 1.58l4.01 4.01c.38.37.89.58 1.42.58h6.1c1 0 1.84-.73 1.98-1.72l.63-4.47c.12-.85-.32-1.69-1.09-2.07l-4.08-2.03z",
}

export function MatIcon(p: { name: string; size?: number; class?: string }) {
  const s = () => p.size ?? 22
  return (
    <Show when={MAT_ROUND[p.name]} fallback={<Icon name={p.name} size={s()} class={p.class} />}>
      {d => <svg class={`icon ${p.class ?? ""}`} width={s()} height={s()} viewBox="0 0 24 24" aria-hidden="true"><path d={d()} fill="currentColor" stroke="none" /></svg>}
    </Show>
  )
}

export function InfoButton(p: { title: string; info: string }) {
  const [open, setOpen] = createSignal(false)
  return (
    <>
      <button type="button" class="st-info-btn" aria-label={`About ${uiTitle(p.title)}`} title={`About ${uiTitle(p.title)}`} onClick={e => { e.stopPropagation(); setOpen(true) }}>
        <Icon name="Info" size={18} />
      </button>
      <Show when={open()}>
        <Dialog title={uiTitle(p.title)} onClose={() => setOpen(false)} buttons={<Button kind="main" onClick={() => setOpen(false)}>Got It</Button>}>
          <p>{p.info}</p>
        </Dialog>
      </Show>
    </>
  )
}

export function ToggleRow(p: {
  icon?: string
  title: string
  info?: string
  detail?: string
  on: boolean
  pending?: Pending
  onChange: (on: boolean) => void
}) {
  const shown = () => (p.pending ? !!p.pending.value : p.on)
  return (
    <div class="set-row">
      <Show when={p.icon}><MatIcon name={p.icon!} size={22} class="dim" /></Show>
      <span class="grow">
        <span class="st-title-line">
          <b>{uiTitle(p.title)}</b>
          <Show when={p.info}><InfoButton title={p.title} info={p.info!} /></Show>
        </span>
        <Show when={p.pending?.wait} fallback={<Show when={p.detail}><small class="st-detail">{p.detail}</small></Show>}>
          <small class="st-wait"><span class="spin" />Confirm on your phone</small>
        </Show>
      </span>
      <Switch label={uiTitle(p.title)} on={shown()} disabled={!!p.pending} onChange={p.onChange} />
    </div>
  )
}

export function SegmentRow<T extends string | number>(p: {
  icon?: string
  title: string
  detail?: string
  options: [T, string][]
  value: T
  pending?: Pending
  onPick: (v: T) => void
}) {
  const shown = () => (p.pending ? (p.pending.value as T) : p.value)
  return (
    <div class="set-row">
      <Show when={p.icon}><MatIcon name={p.icon!} size={22} class="dim" /></Show>
      <span class="grow">
        <b>{uiTitle(p.title)}</b>
        <Show when={p.pending?.wait} fallback={<Show when={p.detail}><small class="st-detail">{p.detail}</small></Show>}>
          <small class="st-wait"><span class="spin" />Confirm on your phone</small>
        </Show>
      </span>
      <div class="segments" role="radiogroup" aria-label={uiTitle(p.title)}>
        <For each={p.options}>{([val, label]) => (
          <button type="button" role="radio" aria-checked={val === shown()} disabled={!!p.pending} onClick={() => { if (val !== p.value) p.onPick(val) }}>{label}</button>
        )}</For>
      </div>
    </div>
  )
}

/** PickListRow in McpSettings.kt: expandable choice row with check mark, search when >10, Show All when >12. */
export function PickListRow(p: {
  icon?: string
  title: string
  options: [string | null, string][]
  picked: string | null
  pending?: Pending
  onPick: (v: string | null) => void
}) {
  const [open, setOpen] = createSignal(false)
  const [all, setAll] = createSignal(false)
  const [q, setQ] = createSignal("")
  let row!: HTMLButtonElement
  const shown = () => (p.pending ? ((p.pending.value as string | null) ?? null) : p.picked)
  const currentLabel = () => p.options.find(([v]) => v === shown())?.[1] ?? "Default"
  const filtered = createMemo(() => {
    const query = q().trim().toLowerCase()
    return p.options.filter(([, label]) => !query || label.toLowerCase().includes(query))
  })
  const visible = createMemo(() => {
    const list = filtered()
    if (all() || q().trim() || list.length <= MODELS_SHORT + 1) return list
    return list.filter(([v], i) => i < MODELS_SHORT || v === shown())
  })
  return (
    <div>
      <button ref={row} type="button" class="st-row-btn" aria-expanded={open()} disabled={!!p.pending} onClick={() => setOpen(!open())}>
        <Show when={p.icon}><MatIcon name={p.icon!} size={22} class="dim" /></Show>
        <span class="grow">
          <b>{uiTitle(p.title)}</b>
          <Show when={p.pending?.wait}><small class="st-wait"><span class="spin" />Confirm on your phone</small></Show>
        </span>
        <span class="st-row-val">{currentLabel()}</span>
        <Icon name="Down" size={18} class="turn" />
      </button>
      <Fold open={open()}>
        <div class="st-pick-body">
          <Show when={p.options.length > 10}>
            <div class="st-pick-search">
              <label class="search"><Icon name="Search" size={16} /><input value={q()} onInput={e => setQ(e.currentTarget.value)} placeholder="Search" aria-label={`Search ${uiTitle(p.title)}`} /></label>
            </div>
          </Show>
          <div role="radiogroup" aria-label={uiTitle(p.title)}>
            <For each={visible()}>{([val, label]) => (
              <button type="button" class="st-pick-opt" role="radio" aria-checked={val === shown()} onClick={() => { if (val !== p.picked) p.onPick(val); setOpen(false); setQ(""); row.focus({ preventScroll: true }) }}>
                <span class="grow">{label}</span>
                <Show when={val === shown()}><Icon name="Check" size={18} class="st-check" /></Show>
              </button>
            )}</For>
          </div>
          <Show when={visible().length < filtered().length}>
            <button type="button" class="st-pick-more" onClick={() => setAll(true)}>
              <Icon name="Down" size={16} />
              <span>Show All {filtered().length}</span>
            </button>
          </Show>
        </div>
      </Fold>
    </div>
  )
}
