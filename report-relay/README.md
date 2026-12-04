# Tiviate report relay

Receives the reports viewers choose to send from Tiviate (**Settings → About → Send a report to the developer**, or
after a crash) and files each one as an issue in the developer's **private** reports repository. It stores nothing
itself. What a report holds: [../PRIVACY.md](../PRIVACY.md).

- `src/index.js`: the whole relay (checks a report, at most 5 a minute from one address, files it on GitHub).
- `test/index.test.mjs`: `npm test` (Node 20+, no dependencies).

## Setting it up (once)

1. A private repository for the reports, e.g. `Amitk2108/tiviate-reports` (set in `wrangler.toml` as `REPORTS_REPO`).
   GitHub emails you about each new issue there.
2. A fine-grained GitHub token: **Settings → Developer settings → Fine-grained tokens**, repository access *only*
   `tiviate-reports`, permission **Issues: Read and write**, nothing else.
3. A free Cloudflare account, then from this folder:

   ```sh
   npx wrangler login
   npx wrangler secret put GITHUB_TOKEN     # paste the token when asked; it is never in a file
   npx wrangler deploy
   ```

4. Put the address `wrangler deploy` prints (`https://tiviate-reports.<your-subdomain>.workers.dev`) in
   `Reports.RELAY` (`app/src/main/java/app/tiviate/data/Reports.kt`). The app shows "Send a report to the developer"
   only when it is set.

To stop reports, run `npx wrangler delete` or revoke the token.
