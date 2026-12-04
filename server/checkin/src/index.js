// Check-in service for Photo Frame for Portal.
//
// Portals can't be reached from outside their home network, so each one checks in here every
// 15 minutes: it sends a status report (version, settings, album, recent log lines) and gets back
// any settings changes and commands queued for it. The status page at / lets the owner see each
// Portal and change it.
//
//   POST /v1/checkin                      device: report in, settings + commands out
//   GET  /v1/admin/devices                admin: list devices
//   GET  /v1/admin/devices/:id            admin: one device, with its last report
//   PUT  /v1/admin/devices/:id            admin: {name?, settings?} rename / queue settings changes
//   POST /v1/admin/devices/:id/commands   admin: {type} queue a command
//   DELETE /v1/admin/devices/:id          admin: forget a device
//   GET  /                                status page (asks for the admin token)
//
// Devices identify themselves with a random id and secret they create on first run
// (X-Device-Id + Authorization: Bearer <secret>). The first check-in registers the device; after
// that only the same secret is accepted. Admin calls need Authorization: Bearer <ADMIN_TOKEN>.

import PAGE from "./page.html";

const MAX_DEVICES = 25;
const MAX_BODY = 256 * 1024;
const NORMAL_SECONDS = 15 * 60;
const LIVE_SECONDS = 60;
const LIVE_FOR_MS = 30 * 60_000;

/** Settings a Portal accepts remotely, with their allowed values. Mirrors RemoteConfig.java. */
const SETTINGS = {
  enabled: "bool", shuffle: "bool", clock: "bool", match_orientation: "bool",
  transitions_on: "bool", ken_burns: "bool", dark_sleep: "bool", camera_motion: "bool",
  slide_sec: [10, 20, 30, 60, 120],
  sleep_min: [2, 5, 10, 30, 60, 0],
  sensitivity: [0, 1, 2],
  transition: [0, 1, 2, 3, 4, 5, 6, 7, 8],
  sync_min: [15, 30, 60, 360, 1440],
  idle_sec: [30, 60, 120, 300, 600],
  album_url: "url",
};
const COMMANDS = ["sync_album", "check_update", "install_update_prompt", "start_slideshow"];

export default {
  async fetch(req, env) {
    try {
      return await route(req, env);
    } catch (e) {
      if (e instanceof HttpError) return json({ error: e.message }, e.status);
      console.error(e);
      return json({ error: "server error" }, 500);
    }
  },
};

class HttpError extends Error {
  constructor(status, message) { super(message); this.status = status; }
}

async function route(req, env) {
  const url = new URL(req.url);
  const path = url.pathname.replace(/\/+$/, "") || "/";
  if (req.method === "GET" && path === "/") {
    return new Response(PAGE, { headers: { "content-type": "text/html; charset=utf-8", "cache-control": "no-store" } });
  }
  if (req.method === "POST" && path === "/v1/checkin") return checkin(req, env);

  if (path.startsWith("/v1/admin/")) {
    await requireAdmin(req, env);
    if (req.method === "GET" && path === "/v1/admin/devices") return listDevices(env);
    const m = path.match(/^\/v1\/admin\/devices\/([a-f0-9]{16})(\/commands)?$/);
    if (m) {
      const id = m[1];
      if (m[2] && req.method === "POST") return queueCommand(req, env, id);
      if (!m[2] && req.method === "GET") return json(publicRecord(await load(env, id, true)));
      if (!m[2] && req.method === "PUT") return updateDevice(req, env, id);
      if (!m[2] && req.method === "DELETE") { await env.DEVICES.delete(key(id)); return json({ ok: true }); }
    }
  }
  throw new HttpError(404, "not found");
}

// ---------- device check-in ----------

async function checkin(req, env) {
  const id = req.headers.get("x-device-id") || "";
  const secret = (req.headers.get("authorization") || "").replace(/^Bearer\s+/i, "");
  if (!/^[a-f0-9]{16}$/.test(id) || !/^[a-f0-9]{64}$/.test(secret)) throw new HttpError(401, "bad credentials");
  const body = await readJson(req);
  const hash = await sha256(secret);

  let rec = await load(env, id, false);
  const now = Date.now();
  if (!rec) {
    const existing = await env.DEVICES.list({ prefix: "device:", limit: MAX_DEVICES + 1 });
    if (existing.keys.length >= MAX_DEVICES) throw new HttpError(403, "device limit reached");
    rec = { id, secretHash: hash, name: "", created: now, desired: { version: 0, settings: {} }, commands: [] };
  } else if (!(await sameHash(rec.secretHash, hash))) {
    throw new HttpError(401, "bad credentials");
  }

  rec.lastSeen = now;
  rec.lastIp = req.headers.get("cf-connecting-ip") || "";
  rec.report = typeof body.report === "object" && body.report ? body.report : {};
  const applied = Number(body.appliedVersion) || 0;

  const reply = {
    settings: rec.desired.version > applied ? rec.desired : null,
    commands: rec.commands || [],
    next_seconds: rec.liveUntil > now ? LIVE_SECONDS : NORMAL_SECONDS,
  };
  rec.commands = [];
  await env.DEVICES.put(key(id), JSON.stringify(rec));
  return json(reply);
}

// ---------- admin ----------

async function requireAdmin(req, env) {
  const token = (req.headers.get("authorization") || "").replace(/^Bearer\s+/i, "");
  if (!env.ADMIN_TOKEN || env.ADMIN_TOKEN.length < 20) throw new HttpError(500, "ADMIN_TOKEN is not set (needs 20+ characters)");
  if (!token || !(await sameHash(await sha256(token), await sha256(env.ADMIN_TOKEN)))) throw new HttpError(401, "bad admin token");
}

async function listDevices(env) {
  const out = [];
  let cursor;
  do {
    const page = await env.DEVICES.list({ prefix: "device:", cursor });
    for (const k of page.keys) {
      const rec = await env.DEVICES.get(k.name, "json");
      if (!rec) continue;
      const r = rec.report || {};
      out.push({
        id: rec.id, name: rec.name, lastSeen: rec.lastSeen || 0, created: rec.created,
        model: r.device?.model || "", version: r.app?.versionName || "",
        photos: r.photos?.total ?? null, albumStatus: r.album?.status || "",
        pending: rec.desired.version > (r.appliedVersion || 0), liveUntil: rec.liveUntil || 0,
      });
    }
    cursor = page.list_complete ? undefined : page.cursor;
  } while (cursor);
  out.sort((a, b) => b.lastSeen - a.lastSeen);
  return json(out);
}

async function updateDevice(req, env, id) {
  const rec = await load(env, id, true);
  const body = await readJson(req);
  if (typeof body.name === "string") rec.name = body.name.slice(0, 60);
  if (body.settings && typeof body.settings === "object") {
    const clean = validateSettings(body.settings);
    if (Object.keys(clean).length) {
      // Only what changed is sent; the Portal keeps everything else as it is.
      rec.desired = { version: rec.desired.version + 1, settings: clean, at: Date.now() };
    }
  }
  await env.DEVICES.put(key(id), JSON.stringify(rec));
  return json(publicRecord(rec));
}

async function queueCommand(req, env, id) {
  const rec = await load(env, id, true);
  const { type } = await readJson(req);
  if (type === "live") {
    rec.liveUntil = Date.now() + LIVE_FOR_MS;     // check in every minute for the next 30 minutes
  } else if (COMMANDS.includes(type)) {
    rec.commands = (rec.commands || []).filter((c) => c.type !== type);
    rec.commands.push({ type, at: Date.now() });
  } else {
    throw new HttpError(400, "unknown command");
  }
  await env.DEVICES.put(key(id), JSON.stringify(rec));
  return json(publicRecord(rec));
}

function validateSettings(input) {
  const out = {};
  for (const [k, v] of Object.entries(input)) {
    const rule = SETTINGS[k];
    if (!rule) throw new HttpError(400, `unknown setting: ${k}`);
    if (rule === "bool") {
      if (typeof v !== "boolean") throw new HttpError(400, `${k} must be true or false`);
    } else if (rule === "url") {
      if (typeof v !== "string" || v.length > 500 || (v !== "" && !/^https:\/\//.test(v))) {
        throw new HttpError(400, `${k} must be an https link, or empty to remove the album`);
      }
    } else if (!rule.includes(v)) {
      throw new HttpError(400, `${k} must be one of ${rule.join(", ")}`);
    }
    out[k] = v;
  }
  return out;
}

// ---------- helpers ----------

const key = (id) => `device:${id}`;

async function load(env, id, required) {
  const rec = await env.DEVICES.get(key(id), "json");
  if (!rec && required) throw new HttpError(404, "no such device");
  return rec;
}

function publicRecord(rec) {
  const { secretHash, ...rest } = rec;
  return rest;
}

async function readJson(req) {
  const len = Number(req.headers.get("content-length") || 0);
  if (len > MAX_BODY) throw new HttpError(413, "too large");
  const text = await req.text();
  if (text.length > MAX_BODY) throw new HttpError(413, "too large");
  if (!text) return {};
  try { return JSON.parse(text); } catch { throw new HttpError(400, "bad json"); }
}

async function sha256(s) {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
  return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

async function sameHash(a, b) {
  const ea = new TextEncoder().encode(a), eb = new TextEncoder().encode(b);
  return ea.length === eb.length && crypto.subtle.timingSafeEqual(ea, eb);
}

function json(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status, headers: { "content-type": "application/json", "cache-control": "no-store" },
  });
}
