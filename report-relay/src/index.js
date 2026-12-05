// Tiviate report relay.
//
// When a viewer chooses "Send a report to the developer" in Tiviate (or turned on automatic crash reports), the app
// posts the report here, and this files it as an issue in the developer's private reports repository. Nothing else
// is kept: no database, no analytics. What a report holds is listed in ../PRIVACY.md.
//
// Settings (Cloudflare): REPORTS_REPO ("owner/name"), the GITHUB_TOKEN secret (fine-grained, Issues: write on that
// repository only) and the LIMITER rate-limiting binding (see wrangler.toml).

/** Largest report accepted, in bytes. */
export const MAX_BYTES = 300_000;
/** GitHub takes at most 65,536 characters in an issue body; the newest part of the log is kept. */
export const BODY_LIMIT = 60_000;

// report: sent by a viewer; crash: Tiviate closed; problem: something Tiviate noticed itself (all opt-in for automatic ones).
const KINDS = new Set(["report", "crash", "problem"]);

/** Checks a report's shape; returns an error message, or null when it is fine. */
export function problem(report) {
  if (report === null || typeof report !== "object") return "not a report";
  if (!KINDS.has(report.kind)) return "unknown kind";
  if (typeof report.version !== "string" || !/^\d+\.\d+(\.\d+)?$/.test(report.version)) return "no version";
  if (typeof report.log !== "string" || report.log.length === 0) return "no log";
  for (const field of ["android", "device", "note"]) {
    if (report[field] !== undefined && typeof report[field] !== "string") return `bad ${field}`;
  }
  return null;
}

/** Comments that carry the earlier part of a long log (with the issue, they hold more than MAX_BYTES). */
const MAX_COMMENTS = 5;

/**
 * The issue a report becomes: a short title, the viewer's note, then the newest part of the log; the earlier parts of
 * a long log follow as comments, oldest first, so the whole log arrives.
 */
export function issueFor(report) {
  const note = (report.note || "").trim().slice(0, 2_000);
  const device = `${(report.device || "?").slice(0, 80)} · Android ${(report.android || "?").slice(0, 20)}`;
  const title = `${{ crash: "Crash", problem: "Problem" }[report.kind] || "Report"} · Tiviate ${report.version} · ${device}`;
  const head = [
    `**Tiviate ${report.version}** · ${device} · ${report.kind}`,
    note ? `\n**What happened:**\n\n${note.replace(/```/g, "'''")}` : "\n_(no note)_",
    report.log.length > BODY_LIMIT - 2_500 ? "\n**Log** (newest part; the earlier part is in the comments below):\n" : "\n**Log:**\n",
  ].join("\n");
  const room = BODY_LIMIT - head.length - 20;
  const newest = report.log.slice(-room);
  const comments = [];
  let end = report.log.length - newest.length;
  while (end > 0 && comments.length < MAX_COMMENTS) {
    const start = Math.max(0, end - (BODY_LIMIT - 100));
    comments.unshift(report.log.slice(start, end));
    end = start;
  }
  const fence = (text) => `\`\`\`\n${text.replace(/```/g, "'''")}\n\`\`\``;
  return {
    title: title.slice(0, 200),
    body: `${head}\n${fence((newest.length < report.log.length ? "…\n" : "") + newest)}`,
    labels: [report.kind],
    comments: comments.map((part, i) => `**Earlier log, part ${i + 1} of ${comments.length}**\n${fence((i === 0 && end > 0 ? "…\n" : "") + part)}`),
  };
}

function json(value, status = 200) {
  return new Response(JSON.stringify(value), { status, headers: { "content-type": "application/json" } });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method !== "POST" || url.pathname !== "/report") return json({ error: "not found" }, 404);
    if (Number(request.headers.get("content-length") || 0) > MAX_BYTES) return json({ error: "too big" }, 413);
    if (env.LIMITER) {
      const { success } = await env.LIMITER.limit({ key: request.headers.get("cf-connecting-ip") || "unknown" });
      if (!success) return json({ error: "too many reports, try again in a minute" }, 429);
    }
    const text = await request.text();
    if (text.length > MAX_BYTES) return json({ error: "too big" }, 413);
    let report;
    try {
      report = JSON.parse(text);
    } catch {
      return json({ error: "not JSON" }, 400);
    }
    const why = problem(report);
    if (why) return json({ error: why }, 400);

    const issues = `https://api.github.com/repos/${env.REPORTS_REPO}/issues`;
    const headers = {
      authorization: `Bearer ${env.GITHUB_TOKEN}`,
      accept: "application/vnd.github+json",
      "content-type": "application/json",
      "user-agent": "tiviate-report-relay",
      "x-github-api-version": "2022-11-28",
    };
    const issue = issueFor(report);
    const response = await fetch(issues, {
      method: "POST",
      headers,
      body: JSON.stringify({ title: issue.title, body: issue.body, labels: issue.labels }),
    });
    if (!response.ok) return json({ error: "the report could not be filed" }, 502);
    const { number } = await response.json();
    // The rest of a long log; the report is filed already, so a comment that fails doesn't fail it.
    for (const body of issue.comments) {
      await fetch(`${issues}/${number}/comments`, { method: "POST", headers, body: JSON.stringify({ body }) }).catch(() => null);
    }
    return json({ number });
  },
};
