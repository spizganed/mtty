// The settings of voice (VoiceSettings.kt), for the panel of voice mode and the page Settings. Of this browser alone.
import { For, Show, createSignal, onCleanup, onMount } from "solid-js"
import "./voice.css"
import { PickListRow, SegmentRow, ToggleRow } from "../rows"
import { safeUrl, setToast } from "../state"
import { Button, Dialog, Icon } from "../ui"
import { Setup, setup, stopDictation, withModels } from "./index"
import { removeAll, stored } from "./models"
import { type Patience, keep, prefs } from "./prefs"
import { Ears, LANGUAGES, Player, dropEngines, lang, setLang, setVoiceLanguage, setVolume, voiceLanguage, voiceNames } from "./sound"
import { VOICE_LANGUAGES } from "./models"

/** onChange: another voice. */
export const Speaking = (p: { onChange?: () => void }) => (
  <div class="group st-card">
    <PickListRow title="Voice language" options={VOICE_LANGUAGES.map(l => [l.code, l.name])} picked={voiceLanguage().code} onPick={v => { setVoiceLanguage(v!); p.onChange?.() }} />
    <PickListRow title="Voice" options={voiceNames()} picked={prefs.voice} onPick={v => { keep({ voice: v! }); p.onChange?.() }} />
    <div class="set-row"><b class="grow">Volume</b><input class="vo-volume" type="range" min="0" max="100" value={prefs.volume} aria-label="Volume of the voice" onInput={e => setVolume(+e.currentTarget.value)} /></div>
    <SegmentRow title="You hear it on" options={[["speakers", "Speakers"], ["headphones", "Headphones"]]} value={prefs.headphones ? "headphones" : "speakers"} onPick={v => keep({ headphones: v === "headphones" })} />
    <ToggleRow title="Say when working" info="If the agent starts on a task without a word, voice mode says a short phrase. So you know that it heard you." on={prefs.filler} onChange={filler => keep({ filler })} />
  </div>
)

/** onChange: the microphone must open again. */
export function Listening(p: { onChange?: () => void }) {
  // No resource: its wait would take the whole panel off the page.
  const [mics, setMics] = createSignal<MediaDeviceInfo[]>([])
  const refetch = async () => setMics((await navigator.mediaDevices?.enumerateDevices().catch(() => []) ?? []).filter(d => d.kind === "audioinput" && d.deviceId && d.label && !["default", "communications"].includes(d.deviceId)))
  onMount(() => { void refetch(); navigator.mediaDevices?.addEventListener("devicechange", refetch); onCleanup(() => navigator.mediaDevices?.removeEventListener("devicechange", refetch)) })
  const names = (): [string | null, string][] => {
    const list = mics().map(d => [d.deviceId, d.label] as [string, string])
    return [[null, "Automatic"], ...list, ...(prefs.mic && !list.some(([id]) => id === prefs.mic) ? [[prefs.mic, "Not connected"] as [string, string]] : [])]
  }
  return (
    <div class="group st-card">
      <PickListRow title="Language" options={LANGUAGES.map(l => [l.code, l.name])} picked={lang()} onPick={v => { setLang(v!); p.onChange?.() }} />
      <PickListRow title="Microphone" options={names()} picked={prefs.mic} onPick={mic => { keep({ mic }); p.onChange?.() }} />
      <ToggleRow title="Noise filter" info="Takes background noise out of the microphone before your words are read. Turn it off if your words get lost." on={prefs.filter} onChange={filter => { keep({ filter }); p.onChange?.() }} />
      <SegmentRow<Patience> title="Wait before sending" options={[["fast", "Faster"], ["normal", "Normal"], ["calm", "More patient"]]} value={prefs.patience} onPick={patience => keep({ patience })} />
    </div>
  )
}

function TryIt(p: { onMic: () => void }) {
  const [playing, setPlaying] = createSignal(false), [testing, setTesting] = createSignal<"loading" | "on" | null>(null)
  const [heard, setHeard] = createSignal(""), [level, setLevel] = createSignal(0)
  let voice: Player | undefined, ears: Ears | undefined, timer: ReturnType<typeof setInterval> | undefined, done = ""
  const stopVoice = () => { voice?.close(); voice = undefined; setPlaying(false) }
  const stopMic = () => { clearInterval(timer); ears?.close(); ears = undefined; setTesting(null); setLevel(0) }
  onCleanup(() => { stopVoice(); stopMic() })
  const play = () => { if (playing()) return stopVoice(); void withModels(true, async () => {
    stopVoice()
    const v = (voice = new Player(on => { if (!on && voice === v) stopVoice() }, why => { stopVoice(); setToast({ text: why, error: true }) }))
    setPlaying(true)
    await v.start()
    v.say(voiceLanguage().sample)
  }) }
  const test = () => { if (testing()) return stopMic(); void withModels(false, () => {
    stopMic(); stopDictation()
    done = ""; setHeard(""); setTesting("loading")
    const mic = (ears = new Ears({
      onOpen: () => { setTesting("on"); p.onMic() }, onStart: () => {},
      onWords: w => setHeard(`${done} ${w}`.trim()), onTurn: w => { done = `${done} ${w}`.trim(); setHeard(done) },
      onError: why => { stopMic(); setToast({ text: why, error: true }) },
    }))
    timer = setInterval(() => setLevel(mic.loud), 60)
    void mic.start()
  }) }
  return (
    <div class="group st-card vo-try">
      <div class="vo-tries">
        <Button onClick={play}><Icon name="Volume" size={18} />{playing() ? "Stop" : "Play Voice"}</Button>
        <Button kind={testing() ? "main" : undefined} onClick={test}><Icon name="Mic" size={18} />{testing() ? "Stop" : "Test Mic"}</Button>
      </div>
      <Show when={testing()}><div class="vo-bar"><i style={{ transform: `scaleX(${level()})` }} class="vo-level" /></div></Show>
      <Show when={testing() || heard()}><p class={heard() ? "" : "dim"} aria-live="polite">{heard() || (testing() === "on" ? "Say something…" : "Getting ready…")}</p></Show>
    </div>
  )
}

/** The section Voice of the page Settings. */
export default function VoiceSection() {
  const [size, setSize] = createSignal(0)
  const refetch = async () => setSize(await stored().catch(() => 0))
  onMount(refetch)
  const [asks, setAsks] = createSignal(false), [turn, setTurn] = createSignal(0)
  const safe = !!navigator.mediaDevices?.getUserMedia
  return (
    <div class="vo-page">
      <Show when={setup()}><Setup /></Show>
      <Show when={safe} fallback={<div class="group st-card"><div class="set-row"><Icon name="Mic" size={22} class="dim" /><b class="grow">The microphone needs https</b><Show when={safeUrl()}><Button onClick={() => { location.href = `${safeUrl()}/${location.hash}` }}>Open with https</Button></Show></div></div>}>
        <h3>Try It</h3><TryIt onMic={() => { setTurn(turn() + 1); void refetch() }} />
      </Show>
      <h3>Speaking</h3><Speaking />
      {/* The browser names the microphones only after its yes: the list is made again then. */}
      <h3>Listening</h3><For each={[turn()]}>{() => <Listening />}</For>
      <h3>Message Box</h3>
      <div class="group st-card">
        <ToggleRow title="Microphone button" on={prefs.micButton} onChange={micButton => keep({ micButton })} />
        <ToggleRow title="Voice mode" on={prefs.modeButton} onChange={modeButton => keep({ modeButton })} />
      </div>
      <Show when={size()}><h3>Models</h3><div class="group st-card"><Button kind="row" class="no" onClick={() => setAsks(true)}><span class="grow"><span>Delete Models ({Math.round(size() / 1e6)} MB)</span></span></Button></div></Show>
      <Show when={asks()}>
        <Dialog title="Delete Models?" onClose={() => setAsks(false)} buttons={<><Button onClick={() => setAsks(false)}>Cancel</Button><Button kind="main" class="no" onClick={async () => { setAsks(false); dropEngines(); await removeAll().catch(() => setToast({ text: "The models could not be deleted.", error: true })); void refetch() }}>Delete</Button></>}><p>Frees {Math.round(size() / 1e6)} MB on this PC. Voice needs a download again.</p></Dialog>
      </Show>
    </div>
  )
}
