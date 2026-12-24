import solid from "vite-plugin-solid"

// `npm run dev` on the phone talks to the mttyd of mtty dev. Its page is another origin for mttyd, so the proxy sets the header.
const target = "http://127.0.0.1:18768"
const proxy = { target, changeOrigin: true, headers: { origin: target } }

export default {
  plugins: [solid()],
  build: { target: "es2023", assetsInlineLimit: 0 }, // the CSP of web.rs allows no script or font from a data: address
  server: { proxy: { "/ws": { ...proxy, ws: true }, "/me": proxy, "/pair": proxy, "/upload": proxy } },
}
