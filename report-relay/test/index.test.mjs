import { test } from "node:test";
import assert from "node:assert/strict";
import relay, { BODY_LIMIT, issueFor, problem } from "../src/index.js";

const good = { kind: "report", version: "0.7.7", android: "12", device: "Philips 65OLED935", note: "Archive stays live", log: "12-04 Player: Playing index.m3u8" };

test("a report needs a kind, a version and a log", () => {
  assert.equal(problem(good), null);
  assert.equal(problem({ ...good, kind: "ad" }), "unknown kind");
  assert.equal(problem({ ...good, kind: "problem" }), null); // noticed by Tiviate itself
  assert.equal(problem({ ...good, version: "x" }), "no version");
  assert.equal(problem({ ...good, log: "" }), "no log");
  assert.equal(problem({ ...good, note: 5 }), "bad note");
  assert.equal(problem(null), "not a report");
});

test("an issue keeps the note and the newest part of a long log, within GitHub's limit", () => {
  const issue = issueFor({ ...good, log: "old line\n" + "x".repeat(200_000) + "\nnewest line" });
  assert.match(issue.title, /^Report · Tiviate 0\.7\.7 · Philips 65OLED935 · Android 12$/);
  assert.ok(issue.body.includes("Archive stays live"));
  assert.ok(issue.body.includes("newest line"));
  assert.ok(!issue.body.includes("old line"));
  assert.ok(issue.body.length <= BODY_LIMIT, `${issue.body.length}`);
  assert.deepEqual(issue.labels, ["report"]);
});

test("a report is filed as an issue in the private repository, and its number comes back", async () => {
  const calls = [];
  globalThis.fetch = async (url, init) => {
    calls.push({ url, init });
    return new Response(JSON.stringify({ number: 42 }), { status: 201 });
  };
  const env = { REPORTS_REPO: "owner/tiviate-reports", GITHUB_TOKEN: "t0ken", LIMITER: { limit: async () => ({ success: true }) } };
  const response = await relay.fetch(new Request("https://relay.example/report", { method: "POST", body: JSON.stringify(good) }), env);
  assert.equal(response.status, 200);
  assert.deepEqual(await response.json(), { number: 42 });
  assert.equal(calls[0].url, "https://api.github.com/repos/owner/tiviate-reports/issues");
  assert.equal(calls[0].init.headers.authorization, "Bearer t0ken");
});

test("a long log arrives whole: the newest part in the issue, the earlier parts as comments, oldest first", async () => {
  const log = Array.from({ length: 6_000 }, (_, i) => `line ${i} ${"x".repeat(20)}`).join("\n"); // ~170 KB
  const calls = [];
  globalThis.fetch = async (url, init) => {
    calls.push({ url, body: JSON.parse(init.body).body });
    return new Response(JSON.stringify({ number: 42 }), { status: 201 });
  };
  const env = { REPORTS_REPO: "owner/tiviate-reports", GITHUB_TOKEN: "t", LIMITER: { limit: async () => ({ success: true }) } };
  const response = await relay.fetch(new Request("https://relay.example/report", { method: "POST", body: JSON.stringify({ ...good, log }) }), env);
  assert.deepEqual(await response.json(), { number: 42 });
  const comments = calls.slice(1);
  assert.ok(comments.length >= 2, `${comments.length} comments`);
  for (const c of comments) assert.equal(c.url, "https://api.github.com/repos/owner/tiviate-reports/issues/42/comments");
  for (const c of calls) assert.ok(c.body.length < 65_536, `${c.body.length}`);
  const all = [...comments.map((c) => c.body), calls[0].body].join("\n");
  for (const n of [0, 1, 2_999, 5_998, 5_999]) assert.ok(all.includes(`line ${n} `), `line ${n} is missing`);
  assert.ok(comments[0].body.includes("line 0 "), "the first comment starts with the oldest lines");
});

test("anything else is turned away before GitHub is asked", async () => {
  let asked = false;
  globalThis.fetch = async () => { asked = true; return new Response("{}"); };
  const env = { REPORTS_REPO: "o/r", GITHUB_TOKEN: "t", LIMITER: { limit: async () => ({ success: true }) } };
  assert.equal((await relay.fetch(new Request("https://relay.example/report"), env)).status, 404);
  assert.equal((await relay.fetch(new Request("https://relay.example/report", { method: "POST", body: "{" }), env)).status, 400);
  assert.equal((await relay.fetch(new Request("https://relay.example/report", { method: "POST", body: JSON.stringify({ ...good, kind: "spam" }) }), env)).status, 400);
  const slow = { ...env, LIMITER: { limit: async () => ({ success: false }) } };
  assert.equal((await relay.fetch(new Request("https://relay.example/report", { method: "POST", body: JSON.stringify(good) }), slow)).status, 429);
  assert.equal(asked, false);
});
