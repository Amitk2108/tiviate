// npm test (Node 22.5+, no dependencies): the relay's rules on a real SQLite database standing in for D1.
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { DatabaseSync } from "node:sqlite";
import relay, { idOf } from "../src/index.js";

/** D1's prepare/bind/first/run on node:sqlite (BLOBs come back as bytes, as on D1). */
function fakeD1() {
  const sql = new DatabaseSync(":memory:");
  sql.exec(readFileSync(new URL("../schema.sql", import.meta.url), "utf8"));
  const value = (v) => (v instanceof ArrayBuffer ? new Uint8Array(v) : v);
  return {
    sql,
    prepare(query) {
      let args = [];
      const stmt = {
        bind: (...a) => { args = a.map(value); return stmt; },
        first: async () => sql.prepare(query).get(...args) ?? null,
        run: async () => ({ meta: { changes: Number(sql.prepare(query).run(...args).changes) } }),
      };
      return stmt;
    },
  };
}

const TOKEN = "bpoM8PxleJXt0T_2kNOVY_ImEtCTHsGZG3kmm0vrdWk";
const env = () => ({ DB: fakeD1() });
const call = (e, method, { token = TOKEN, body, headers = {} } = {}) =>
  relay.fetch(new Request("https://sync.example/v1/sync", {
    method, body, headers: { ...(token ? { Authorization: `Bearer ${token}` } : {}), ...headers },
  }), e);

test("a setup is kept under the token's hash only, as the app sent it", async () => {
  const e = env();
  const sealed = new Uint8Array([1, 2, 3, 250]);
  assert.equal((await call(e, "GET")).status, 404);
  const made = await call(e, "PUT", { body: sealed, headers: { "If-None-Match": "*" } });
  assert.equal(made.status, 200);
  assert.equal(made.headers.get("ETag"), '"1"');
  const got = await call(e, "GET");
  assert.equal(got.status, 200);
  assert.deepEqual(new Uint8Array(await got.arrayBuffer()), sealed);
  const row = e.DB.sql.prepare("SELECT id FROM setups").get();
  assert.equal(row.id, await idOf(`Bearer ${TOKEN}`));
  assert.ok(!JSON.stringify(e.DB.sql.prepare("SELECT * FROM setups").all()).includes(TOKEN), "the token itself isn't stored");
});

test("with the relay's secret, the stored name is an HMAC of the token, not its plain hash", async () => {
  const e = { ...env(), ID_PEPPER: "test-pepper" };
  await call(e, "PUT", { body: "a", headers: { "If-None-Match": "*" } });
  const row = e.DB.sql.prepare("SELECT id FROM setups").get();
  assert.equal(row.id, await idOf(`Bearer ${TOKEN}`, "test-pepper"));
  assert.notEqual(row.id, await idOf(`Bearer ${TOKEN}`));
  assert.equal((await call(e, "GET")).status, 200);
  assert.equal((await call({ DB: e.DB }, "GET")).status, 404, "without the secret it can't be found");
});

test("only the version a device read is replaced", async () => {
  const e = env();
  await call(e, "PUT", { body: "a", headers: { "If-None-Match": "*" } });
  assert.equal((await call(e, "PUT", { body: "b", headers: { "If-None-Match": "*" } })).status, 412, "a second first version");
  assert.equal((await call(e, "PUT", { body: "b" })).status, 428, "a blind write");
  assert.equal((await call(e, "PUT", { body: "b", headers: { "If-Match": '"1"' } })).headers.get("ETag"), '"2"');
  assert.equal((await call(e, "PUT", { body: "c", headers: { "If-Match": '"1"' } })).status, 412, "an older version");
  assert.equal(await (await call(e, "GET")).text(), "b");
});

test("a deleted code keeps a mark: it can't be read or filled again", async () => {
  const e = env();
  await call(e, "PUT", { body: "a", headers: { "If-None-Match": "*" } });
  assert.equal((await call(e, "DELETE")).status, 204);
  assert.equal((await call(e, "GET")).status, 410);
  assert.equal((await call(e, "PUT", { body: "b", headers: { "If-Match": '"2"' } })).status, 410);
  assert.equal((await call(e, "PUT", { body: "b", headers: { "If-None-Match": "*" } })).status, 410);
  assert.equal(e.DB.sql.prepare("SELECT data FROM setups").get().data, null, "the setup itself is gone");
});

test("bad tokens, big setups and other paths are refused", async () => {
  const e = env();
  assert.equal((await call(e, "GET", { token: null })).status, 401);
  assert.equal((await call(e, "GET", { token: "short" })).status, 401);
  assert.equal((await call(e, "PUT", { body: new Uint8Array(1_900_001), headers: { "If-None-Match": "*" } })).status, 413);
  assert.equal((await call(e, "PUT", { body: new Uint8Array(0), headers: { "If-None-Match": "*" } })).status, 400);
  assert.equal((await call(e, "POST")).status, 405);
  assert.equal((await relay.fetch(new Request("https://sync.example/other"), e)).status, 404);
  assert.equal(await (await relay.fetch(new Request("https://sync.example/v1/health"), e)).text(), "ok");
});

test("too many requests from one address wait a minute", async () => {
  const e = { ...env(), LIMITER: { limit: async () => ({ success: false }) } };
  assert.equal((await call(e, "GET")).status, 429);
});

test("setups no device opened for 180 days are cleaned up; read ones stay", async () => {
  const e = env();
  await call(e, "PUT", { body: "a", headers: { "If-None-Match": "*" } });
  await call(e, "PUT", { token: "x".repeat(43), body: "b", headers: { "If-None-Match": "*" } });
  const old = Date.now() - 200 * 86_400_000;
  e.DB.sql.prepare("UPDATE setups SET seen = ?").run(old);
  assert.equal((await call(e, "GET")).status, 200, "this one is opened: seen again");
  await relay.scheduled({}, e);
  assert.equal((await call(e, "GET")).status, 200);
  assert.equal((await call(e, "GET", { token: "x".repeat(43) })).status, 404);
});
