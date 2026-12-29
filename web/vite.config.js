import solid from "vite-plugin-solid"

// `npm run dev` on the phone talks to the mttyd of mtty dev. Its page is another origin for mttyd, so the proxy sets the header.
const target = "http://127.0.0.1:17777"
const proxy = { target, changeOrigin: true, headers: { origin: target } }

/** The page has no shared memory, and one build of the engine runs in each browser: the others would add 16 MB. sound.ts gives its URL. */
const onePhonon = () => ({
  name: "one-phonon", enforce: "pre",
  transform(code, id) {
    if (!id.includes("/phonon-tts/")) return
    const cut = (from, to) => { if (!code.includes(from)) throw new Error(`phonon-tts changed: ${from}`); code = code.replace(from, to) }
    if (id.includes("/phonon-tts/worker.js")) {
      cut("await import('./wasm-threads/phonon_tts.js')", "null")
      cut("new URL('./wasm-threads/phonon_tts_simd_bg.wasm', import.meta.url)", "undefined")
      cut("new URL('./wasm/phonon_tts_simd_bg.wasm', import.meta.url)", "undefined")
    } else if (id.includes("/wasm/phonon_tts.js")) cut("new URL('phonon_tts_bg.wasm', import.meta.url)", "undefined")
    else return
    return { code, map: null }
  },
})

export default {
  plugins: [onePhonon(), solid()],
  worker: { format: "es", plugins: () => [onePhonon()] },
  build: { target: "es2023", assetsInlineLimit: 0 }, // the CSP of web.rs allows no script or font from a data: address
  server: { proxy: { "/ws": { ...proxy, ws: true }, "/me": proxy, "/pair": proxy, "/upload": proxy } },
}
