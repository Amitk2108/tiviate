// Tiviate's sync relay (README.md): keeps each sync code's setup exactly as the app sealed it on the device
// (AES-256-GCM, with a key the app makes from the code). It never sees a code, a key or a setup: only a token made
// from the code, which it keeps as an HMAC under its own secret (ID_PEPPER), and the sealed bytes. It logs nothing.
// One-time link codes (/v1/link) work the same way: a sync code sealed with a key made from a short link code, kept for
// at most 10 minutes and handed out once.

const MAX_BYTES = 1_900_000; // D1 keeps up to 2 MB in one value
const DAY_MS = 86_400_000;
const KEEP_DAYS = 180; // a setup no device opened for this long is deleted, and so is a deleted code's mark
const LINK_MS = 10 * 60_000; // a link code's sealed sync code is kept this long at most
const LINK_MAX_BYTES = 4096; // a sealed sync code is under 100 bytes

export default {
  async fetch(request, env) {
    const { pathname } = new URL(request.url);
    if (pathname === "/v1/health") return text(200, "ok");
    if (pathname !== "/v1/sync" && pathname !== "/v1/link") return text(404, "not found");
    const id = await idOf(request.headers.get("Authorization"), env.ID_PEPPER);
    if (!id) return text(401, "a sync token is needed");
    if (env.LIMITER) {
      // Per address: a household's devices together stay far below it.
      const { success } = await env.LIMITER.limit({ key: request.headers.get("CF-Connecting-IP") || id });
      if (!success) return text(429, "too many requests, try again in a minute");
    }
    if (pathname === "/v1/link") {
      switch (request.method) {
        case "GET": return takeLink(env.DB, id);
        case "PUT": return putLink(env.DB, id, request);
        case "DELETE": return removeLink(env.DB, id);
        default: return text(405, "method not allowed");
      }
    }
    switch (request.method) {
      case "GET": return get(env.DB, id);
      case "PUT": return put(env.DB, id, request);
      case "DELETE": return remove(env.DB, id);
      default: return text(405, "method not allowed");
    }
  },

  async scheduled(_event, env) {
    await env.DB.prepare("DELETE FROM setups WHERE seen < ?").bind(Date.now() - KEEP_DAYS * DAY_MS).run();
    await env.DB.prepare("DELETE FROM links WHERE expires < ?").bind(Date.now()).run();
  },
};

/**
 * The only name a setup has here (hex): the token's HMAC-SHA256 under the relay's secret, so a copy of the database
 * alone can't be used to try codes; its SHA-256 where no secret is set (someone's own copy of the relay).
 */
export async function idOf(header, pepper) {
  const m = /^Bearer ([A-Za-z0-9_-]{43})$/.exec(header || "");
  if (!m) return null;
  const data = new TextEncoder().encode(m[1]);
  const digest = pepper
    ? await crypto.subtle.sign("HMAC", await crypto.subtle.importKey("raw", new TextEncoder().encode(pepper), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]), data)
    : await crypto.subtle.digest("SHA-256", data);
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

async function get(db, id) {
  const row = await db.prepare("SELECT rev, data, seen FROM setups WHERE id = ?").bind(id).first();
  if (!row) return text(404, "no setup for this code");
  if (row.data === null) return text(410, "this code was changed or deleted");
  const now = Date.now();
  // Devices that only receive keep the setup alive too (one write a day at most).
  if (now - row.seen > DAY_MS) await db.prepare("UPDATE setups SET seen = ? WHERE id = ?").bind(now, id).run();
  return new Response(new Uint8Array(row.data), {
    headers: { "Content-Type": "application/octet-stream", ETag: `"${row.rev}"`, "Cache-Control": "no-store" },
  });
}

/** Replaces the version the device read (If-Match), or makes a code's first one (If-None-Match: *); never blindly. */
async function put(db, id, request) {
  if (Number(request.headers.get("Content-Length") || 0) > MAX_BYTES) return text(413, "the setup is too big");
  const data = await request.arrayBuffer();
  if (data.byteLength > MAX_BYTES) return text(413, "the setup is too big");
  if (data.byteLength === 0) return text(400, "no setup sent");
  const ifMatch = request.headers.get("If-Match");
  const create = request.headers.get("If-None-Match") === "*";
  if (!create && !ifMatch) return text(428, "If-Match or If-None-Match: * is needed");
  const now = Date.now();
  if (create) {
    const r = await db.prepare("INSERT INTO setups (id, rev, data, seen) VALUES (?, 1, ?, ?) ON CONFLICT(id) DO NOTHING").bind(id, data, now).run();
    if (r.meta.changes === 1) return saved(1);
  } else {
    const rev = Number(/^"(\d+)"$/.exec(ifMatch)?.[1]);
    if (Number.isSafeInteger(rev)) {
      // One statement: two devices writing at once can't both win.
      const r = await db.prepare("UPDATE setups SET data = ?, rev = rev + 1, seen = ? WHERE id = ? AND rev = ? AND data IS NOT NULL")
        .bind(data, now, id, rev).run();
      if (r.meta.changes === 1) return saved(rev + 1);
    }
  }
  const row = await db.prepare("SELECT data IS NULL AS gone FROM setups WHERE id = ?").bind(id).first();
  if (row && row.gone) return text(410, "this code was changed or deleted");
  return text(412, "the setup changed meanwhile: read it again");
}

/** Deletes the setup but keeps a mark, so devices still on the code stop instead of filling it again. */
async function remove(db, id) {
  await db.prepare(
    "INSERT INTO setups (id, rev, data, seen) VALUES (?, 1, NULL, ?) ON CONFLICT(id) DO UPDATE SET data = NULL, rev = rev + 1, seen = excluded.seen",
  ).bind(id, Date.now()).run();
  return new Response(null, { status: 204 });
}

/** A new link code's sealed sync code, for LINK_MS; the same link code twice is refused (the app makes another). */
async function putLink(db, id, request) {
  if (Number(request.headers.get("Content-Length") || 0) > LINK_MAX_BYTES) return text(413, "too big for a link");
  const data = await request.arrayBuffer();
  if (data.byteLength > LINK_MAX_BYTES) return text(413, "too big for a link");
  if (data.byteLength === 0) return text(400, "nothing sent");
  const now = Date.now();
  await db.prepare("DELETE FROM links WHERE expires < ?").bind(now).run();
  const r = await db.prepare("INSERT INTO links (id, data, expires) VALUES (?, ?, ?) ON CONFLICT(id) DO NOTHING").bind(id, data, now + LINK_MS).run();
  if (r.meta.changes !== 1) return text(409, "this link code is taken");
  return new Response(null, { status: 201, headers: { "Cache-Control": "no-store" } });
}

/** Hands the sealed sync code out once: read and deleted in one statement, so two devices can't both get it. */
async function takeLink(db, id) {
  const row = await db.prepare("DELETE FROM links WHERE id = ? AND expires >= ? RETURNING data").bind(id, Date.now()).first();
  if (!row) return text(404, "no such link code, or it was used or ran out");
  return new Response(new Uint8Array(row.data), { headers: { "Content-Type": "application/octet-stream", "Cache-Control": "no-store" } });
}

async function removeLink(db, id) {
  await db.prepare("DELETE FROM links WHERE id = ?").bind(id).run();
  return new Response(null, { status: 204 });
}

function saved(rev) {
  return new Response(null, { status: 200, headers: { ETag: `"${rev}"`, "Cache-Control": "no-store" } });
}

function text(status, message) {
  return new Response(message, { status, headers: { "Content-Type": "text/plain; charset=utf-8", "Cache-Control": "no-store" } });
}
