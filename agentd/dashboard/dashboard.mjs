// The QuickBuds dashboard: serves one page on 127.0.0.1 (QB_DASH_PORT, default 48766). The page's Update button asks
// POST /refresh, which reads the report database again through the Cloudflare D1 REST API (a read-only token).
// The token is in CF_API_TOKEN or in ~/.config/cloudflare/d1-token. The last data stays in ~/.config/meowtty/dashboard-data.json.
import http from "node:http";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const DB_ID = "2dd2a67f-4627-4c4c-84dc-bebb9299fc76";
const TOKEN_FILE = path.join(os.homedir(), ".config/cloudflare/d1-token");
const CACHE = path.join(os.homedir(), ".config/meowtty/dashboard-data.json");
let account = null;

async function api(p, body) {
  let token = process.env.CF_API_TOKEN;
  if (!token) {
    try { token = fs.readFileSync(TOKEN_FILE, "utf8").trim(); }
    catch { throw new Error("no token: put the Cloudflare read-only token in ~/.config/cloudflare/d1-token"); }
  }
  const res = await fetch("https://api.cloudflare.com/client/v4" + p, {
    method: body ? "POST" : "GET",
    headers: { Authorization: "Bearer " + token, "Content-Type": "application/json" },
    body: body ? JSON.stringify(body) : undefined,
    signal: AbortSignal.timeout(30000),
  });
  const json = await res.json();
  if (!json.success) throw new Error("Cloudflare: " + JSON.stringify(json.errors).slice(0, 200));
  return json.result;
}

async function q(sql) {
  account ??= (await api("/accounts"))[0].id;
  return (await api(`/accounts/${account}/d1/database/${DB_ID}/query`, { sql }))[0].results;
}

async function build() {
  const one = async sql => (await q(sql))[0];
  return {
    generated: new Date().toISOString().replace(/\.\d+Z$/, "+00:00"),
    daily: await q("SELECT u.day, u.platform, SUM(u.n) AS pings, " +
      "(SELECT COUNT(*) FROM activity a JOIN installs i ON i.id = a.id WHERE a.day = u.day AND i.platform = u.platform) AS active, " +
      "(SELECT COUNT(*) FROM installs i WHERE i.first_day = u.day AND i.platform = u.platform) AS new_installs " +
      "FROM daily_use u GROUP BY u.day, u.platform ORDER BY u.day"),
    versions: await q("SELECT platform, version, COUNT(*) AS installs, SUM(last_day >= date('now','-7 day')) AS seen_7d FROM installs GROUP BY platform, version ORDER BY platform, installs DESC"),
    totals: await one("SELECT COUNT(*) AS installs, SUM(last_day >= date('now','-7 day')) AS seen_7d, SUM(last_day >= date('now','-30 day')) AS seen_30d FROM installs"),
    reports_per_day: await q("SELECT substr(at,1,10) AS day, COUNT(*) AS n, SUM(crash) AS crashes FROM reports GROUP BY day ORDER BY day"),
    reports_summary: await one("SELECT COUNT(*) AS n, SUM(crash) AS crashes, " +
      "SUM(status IN ('new','working')) AS open, MAX(at) AS newest, " +
      "MIN(CASE WHEN status IN ('new','working') THEN at END) AS oldest_open FROM reports"),
    reports_by_model: await q("SELECT model, COUNT(*) AS n, SUM(crash) AS crashes, " +
      "SUM(status IN ('new','working')) AS open, MAX(at) AS last_at " +
      "FROM reports WHERE model != '' GROUP BY model ORDER BY n DESC, last_at DESC LIMIT 25"),
    reports_by_status: await q("SELECT status, COUNT(*) AS n FROM reports GROUP BY status ORDER BY n DESC"),
    reports_by_category: await q("SELECT categories, COUNT(*) AS n FROM reports GROUP BY categories ORDER BY n DESC LIMIT 12"),
    reports_by_app: await q("SELECT app, COUNT(*) AS n FROM reports GROUP BY app ORDER BY n DESC LIMIT 12"),
    open_age: await q("SELECT CASE " +
      "WHEN julianday('now') - julianday(at) < 1 THEN '0-1 d' " +
      "WHEN julianday('now') - julianday(at) < 3 THEN '1-3 d' " +
      "WHEN julianday('now') - julianday(at) < 7 THEN '3-7 d' " +
      "WHEN julianday('now') - julianday(at) < 14 THEN '7-14 d' " +
      "ELSE '14 d+' END AS bucket, COUNT(*) AS n, " +
      "MIN(julianday('now') - julianday(at)) AS ord " +
      "FROM reports WHERE status IN ('new','working') GROUP BY bucket ORDER BY ord"),
    report_details: await q("SELECT id, at, app, model, categories, description, crash, status, note, reply, log " +
      "FROM reports ORDER BY id DESC LIMIT 150"),
  };
}

function save(data) {
  fs.mkdirSync(path.dirname(CACHE), { recursive: true });
  fs.writeFileSync(CACHE, JSON.stringify(data));
}

function page(data) {
  const tpl = fs.readFileSync(path.join(HERE, "template.html"), "utf8");
  return tpl.replace("/*DATA*/null", () => JSON.stringify(data));
}

let busy = false;
http.createServer(async (req, res) => {
  const send = (code, body, type) => {
    res.writeHead(code, { "Content-Type": type, "Cache-Control": "no-store" });
    res.end(body);
  };
  const url = req.url.split("?")[0];
  if (req.method === "GET" && (url === "/" || url === "/index.html")) {
    let data;
    try { data = JSON.parse(fs.readFileSync(CACHE, "utf8")); }
    catch {
      try { data = await build(); save(data); }
      catch (e) { return send(502, `<meta name=viewport content="width=device-width"><body style="font:16px sans-serif;padding:16px"><h3>No data yet</h3><p>${String(e.message).replace(/</g, "&lt;")}</p>`, "text/html; charset=utf-8"); }
    }
    return send(200, page(data), "text/html; charset=utf-8");
  }
  if (req.method === "POST" && url === "/refresh") {
    if (busy) return send(429, JSON.stringify({ error: "busy" }), "application/json");
    busy = true;
    try { const data = await build(); save(data); send(200, JSON.stringify(data), "application/json"); }
    catch (e) { send(502, JSON.stringify({ error: String(e.message) }), "application/json"); }
    finally { busy = false; }
    return;
  }
  send(404, "not found", "text/plain");
}).listen(Number(process.env.QB_DASH_PORT || 48766), "127.0.0.1");
