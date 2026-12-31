// Condiment Reports: the inbox for the patcher's reports.
//
// From the patcher (anyone):
//   POST /v1/report  JSON {"kind": "broken"|"malicious"|"other"|"problem", "subject": "<3-120 chars>",
//                          "text": "<body, up to 2000 chars>", "mod": "<list>:<id>" (not for "problem"), "name",
//                          "version", "list", "game", "patcher", "install": "<32 hex>", "diagnosed": true,
//                          "logs": "<base64 zip, optional, up to 4 MB>", "logs_consent": true (needed with logs)}
//                    The two flags are the form's ticks: "I've narrowed it down" and "I agree to send my logs".
//                    -> {"ok": true, "id"}
//   POST /v1/mine    JSON {"install": "<32 hex>"}  -> {"keep_days", "keep_closed_days", "reports": [{id, at, kind, subject,
//                          mod, name, version, status, reply, updated, closed}]}   that install's reports
// For the review app (Authorization: Bearer <ADMIN_TOKEN>):
//   GET    /v1/admin/reports[?fresh=1]     {"reports": [...]}  (fresh: not downloaded yet)
//   GET    /v1/admin/reports/<id>/logs     the logs zip
//   POST   /v1/admin/reports/<id>/pulled   downloaded: deletes the logs here, keeps the record
//   POST   /v1/admin/reports/<id>          JSON {"status", "reply"}: what the player sees in My reports
//   DELETE /v1/admin/reports/<id>          removes it entirely (spam)
// A daily cron removes reports KEEP_CLOSED_DAYS after they're resolved or closed, and KEEP_DAYS after they were sent.
// Limits: 10 reports and 120 My reports lookups an hour per IP address.
// Needs: D1 bound as DB (schema.sql), KV bound as LOGS, secrets SALT and ADMIN_TOKEN. See README.md.

const MOD = /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}:[A-Za-z0-9][A-Za-z0-9._-]{0,127}$/;
const SHORT = /^[^\u0000-\u001f]{0,128}$/;
const INSTALL = /^[0-9a-f]{32}$/;
const MOD_KINDS = new Set(["broken", "malicious", "other"]);
const STATUSES = new Set(["new", "looking", "resolved", "dismissed"]);
const ID = /^[0-9a-f-]{36}$/;
const REPORTS_PER_HOUR = 10, LOOKUPS_PER_HOUR = 120;
const MAX_LOGS = 4 * 1024 * 1024, MAX_TEXT = 2000, MAX_REPLY = 2000;
const KEEP_DAYS = 180, KEEP_CLOSED_DAYS = 30, DAY = 86400000;
const LIST = "id, at, kind, mod, name, version, list, game, patcher, subject, text, logs, who, status, reply, updated, pulled, closed";

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    try {
      if (!env.DB || !env.LOGS || !env.SALT || !env.ADMIN_TOKEN) return json({ error: "the service isn't set up yet" }, 500);
      if (url.pathname === "/v1/report" && req.method === "POST") return await report(req, env);
      if (url.pathname === "/v1/mine" && req.method === "POST") return await mine(req, env);
      if (url.pathname.startsWith("/v1/admin/")) {
        if (!(await isAdmin(req, env))) return json({ error: "not allowed" }, 401);
        return await admin(req, env, url);
      }
      return json({ error: "not found" }, 404);
    } catch (e) {
      console.error(e && e.stack || e);
      return json({ error: "server error" }, 500);
    }
  },
  async scheduled(event, env) { await expire(env); },
};

async function body(req, max) {
  const size = Number(req.headers.get("Content-Length") || 0);
  if (size > max) return [null, json({ error: "too big" }, 413)];
  const text = await req.text();
  if (text.length > max) return [null, json({ error: "too big" }, 413)];
  try {
    const b = JSON.parse(text);
    return b && typeof b === "object" ? [b, null] : [null, json({ error: "not a report" }, 400)];
  } catch { return [null, json({ error: "not JSON" }, 400)]; }
}

async function limited(env, req, kind, max) {
  const ip = await hash(env.SALT, "ip", req.headers.get("CF-Connecting-IP") || "");
  const hour = Math.floor(Date.now() / 3600000);
  const seen = await env.DB.prepare(
    "INSERT INTO hits (ip, hour, n) VALUES (?1, ?2, 1) ON CONFLICT (ip, hour) DO UPDATE SET n = n + 1 RETURNING n")
    .bind(kind + ":" + ip, hour).first();
  return [ip, seen && seen.n > max];
}

async function report(req, env) {
  const [b, bad] = await body(req, MAX_LOGS * 1.4 + 16384);
  if (bad) return bad;
  const s = k => typeof b[k] === "string" ? b[k].trim() : "";
  const kind = s("kind"), install = s("install"), subject = s("subject").replace(/[\u0000-\u001f]/g, " ");
  const text = s("text").slice(0, MAX_TEXT);
  const problem = kind === "problem";
  const mod = problem ? "" : s("mod");
  const name = problem ? "" : s("name"), version = problem ? "" : s("version");
  const game = s("game"), patcher = s("patcher");
  const list = !problem && /^https:\/\/[^\s]{1,300}$/.test(s("list")) ? s("list") : "";
  if (!(problem || MOD_KINDS.has(kind)) || (!problem && !MOD.test(mod)) || !INSTALL.test(install)
      || subject.length < 3 || subject.length > 120 || ![name, version, game, patcher].every(x => SHORT.test(x)))
    return json({ error: "that report isn't complete" }, 400);
  if (b.diagnosed !== true) return json({ error: "tick that you've narrowed it down first" }, 400);
  let logs = null;
  if (s("logs")) {
    if (b.logs_consent !== true) return json({ error: "logs need your agreement to send them" }, 400);
    try { logs = Uint8Array.from(atob(s("logs")), c => c.charCodeAt(0)); } catch { return json({ error: "the logs aren't readable" }, 400); }
    if (logs.length > MAX_LOGS) return json({ error: "the logs are too big" }, 413);
    if (logs.length < 4 || logs[0] !== 0x50 || logs[1] !== 0x4b) return json({ error: "the logs aren't a zip" }, 400);
  }
  const [ip, over] = await limited(env, req, "report", REPORTS_PER_HOUR);
  if (over) return json({ error: "too many reports from your network; try again in an hour" }, 429);

  const id = crypto.randomUUID(), now = Date.now();
  if (logs) await env.LOGS.put("logs:" + id, logs, { expirationTtl: KEEP_DAYS * 86400 });
  await env.DB.prepare("INSERT INTO reports (id, at, kind, mod, name, version, list, game, patcher, subject, text, logs, who, ip, updated) " +
                       "VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?2)")
    .bind(id, now, kind, mod, name, version, list, game, patcher, subject, text, logs ? logs.length : 0,
          await hash(env.SALT, "install", install), ip).run();
  return json({ ok: true, id });
}

async function mine(req, env) {
  const [b, bad] = await body(req, 1024);
  if (bad) return bad;
  const install = typeof b.install === "string" ? b.install : "";
  if (!INSTALL.test(install)) return json({ error: "no install id" }, 400);
  const [, over] = await limited(env, req, "mine", LOOKUPS_PER_HOUR);
  if (over) return json({ error: "too many lookups; try again in an hour" }, 429);
  const { results } = await env.DB.prepare(
    "SELECT id, at, kind, subject, mod, name, version, status, reply, updated, closed FROM reports WHERE who = ?1 ORDER BY at DESC LIMIT 100")
    .bind(await hash(env.SALT, "install", install)).all();
  return json({ keep_days: KEEP_DAYS, keep_closed_days: KEEP_CLOSED_DAYS, reports: results });
}

async function admin(req, env, url) {
  const parts = url.pathname.split("/").filter(Boolean);            // v1 admin reports [id] [logs|pulled]
  if (parts[2] !== "reports") return json({ error: "not found" }, 404);
  if (parts.length === 3 && req.method === "GET") {
    const fresh = url.searchParams.get("fresh") === "1";
    const { results } = await env.DB.prepare(`SELECT ${LIST} FROM reports ${fresh ? "WHERE pulled = 0" : ""} ORDER BY at LIMIT 500`).all();
    return json({ reports: results });
  }
  const id = parts[3] || "";
  if (!ID.test(id)) return json({ error: "not found" }, 404);
  if (parts.length === 5 && parts[4] === "logs" && req.method === "GET") {
    const zip = await env.LOGS.get("logs:" + id, "arrayBuffer");
    return zip ? new Response(zip, { headers: { "Content-Type": "application/zip" } }) : json({ error: "no logs" }, 404);
  }
  if (parts.length === 5 && parts[4] === "pulled" && req.method === "POST") {
    await env.DB.prepare("UPDATE reports SET pulled = 1, logs = 0 WHERE id = ?1").bind(id).run();
    await env.LOGS.delete("logs:" + id);
    return json({ ok: true });
  }
  if (parts.length === 4 && req.method === "POST") {
    const [b, bad] = await body(req, 8192);
    if (bad) return bad;
    const status = String(b.status ?? ""), reply = String(b.reply ?? "").slice(0, MAX_REPLY);
    if (!STATUSES.has(status)) return json({ error: "unknown status" }, 400);
    const now = Date.now(), done = status === "resolved" || status === "dismissed";
    const r = await env.DB.prepare(
      "UPDATE reports SET status = ?2, reply = ?3, updated = ?4, closed = CASE WHEN ?5 THEN COALESCE(closed, ?4) ELSE NULL END WHERE id = ?1")
      .bind(id, status, reply, now, done ? 1 : 0).run();
    return r.meta.changes ? json({ ok: true }) : json({ error: "not found (it may have expired)" }, 404);
  }
  if (parts.length === 4 && req.method === "DELETE") {
    await env.DB.prepare("DELETE FROM reports WHERE id = ?1").bind(id).run();
    await env.LOGS.delete("logs:" + id);
    return json({ ok: true });
  }
  return json({ error: "not found" }, 404);
}

async function expire(env) {
  const now = Date.now();
  const { results } = await env.DB.prepare(
    "SELECT id FROM reports WHERE (closed IS NOT NULL AND closed < ?1) OR at < ?2 LIMIT 1000")
    .bind(now - KEEP_CLOSED_DAYS * DAY, now - KEEP_DAYS * DAY).all();
  for (const r of results) {
    await env.LOGS.delete("logs:" + r.id);
    await env.DB.prepare("DELETE FROM reports WHERE id = ?1").bind(r.id).run();
  }
  await env.DB.prepare("DELETE FROM hits WHERE hour < ?1").bind(Math.floor(now / 3600000) - 48).run();
  return results.length;
}

async function isAdmin(req, env) {
  const got = (req.headers.get("Authorization") || "").replace(/^Bearer /, "");
  const [a, b] = await Promise.all([hash("", "token", got), hash("", "token", env.ADMIN_TOKEN)]);
  let d = 0;
  for (let i = 0; i < a.length; i++) d |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return got.length > 0 && d === 0;
}

async function hash(salt, kind, value) {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(salt + "|" + kind + "|" + value));
  return [...new Uint8Array(d)].map(x => x.toString(16).padStart(2, "0")).join("");
}

function json(o, status = 200) {
  return new Response(JSON.stringify(o), { status, headers: { "Content-Type": "application/json" } });
}
