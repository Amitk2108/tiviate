# Tiviate sync relay

Keeps each **sync code**'s setup (Settings → Sync → Sync code) so a viewer's devices can share it, without accounts.
The app locks the setup on the device before sending it; this relay only stores the locked bytes. What it keeps and
why: [../PRIVACY.md](../PRIVACY.md#sync-with-a-code).

- `src/index.js`: the whole relay (about 100 lines).
- `schema.sql`: its two tables (setups, and one-time links).
- `test/index.test.mjs`: `npm test` (Node 22.5+, no dependencies; Node's SQLite stands in for D1).
- The app side: `app/src/main/java/app/tiviate/data/backup/CloudSync.kt`.

## How it works

| On the device | On the relay |
| --- | --- |
| A random 16-character code (80 bits), shared by the viewer's devices | never sent |
| `prk` = PBKDF2-SHA256(code, 100,000 rounds); `token`, `key` = HKDF-Expand(prk, "token" / "key") | sees the token in `Authorization: Bearer`, keeps only HMAC-SHA256(`ID_PEPPER`, token) |
| The setup, gzipped and sealed with AES-256-GCM under `key` | keeps the sealed bytes, a version, and when it was last used |

- `GET /v1/sync`: the sealed setup and its version (`ETag`); 404 when there is none, 410 once deleted.
- `PUT /v1/sync`: with `If-Match: "<version>"` (replaces only the version the device read; 412 when another device
  wrote first) or `If-None-Match: *` (a new code's first setup). A write without either is refused (428).
- `DELETE /v1/sync`: deletes the setup and keeps a mark, so devices still on that code stop (410) instead of filling it
  again. **Change the sync code** in the app uses it for the old code.
- `PUT /v1/link`: a sync code sealed with a key made from a one-time link code (the same PBKDF2 + HKDF steps, salt
  `tiviate-link-v1`, names `link-token` / `link-key`), kept 10 minutes at most; 409 when that link code is taken.
- `GET /v1/link`: hands it out once (read and deleted in one statement); 404 when used, run out or never made.
- `DELETE /v1/link`: takes an unused one back.
- Daily (cron): setups no device opened for 180 days are deleted, and so are link codes nobody used.
- At most 60 requests a minute from one address; setups up to 1.9 MB (D1 keeps up to 2 MB in a value), links up to 4 KB.

## Setting it up (once)

On a free Cloudflare account (Workers and D1 are on the free plan; no card needed):

```sh
npx wrangler login
npx wrangler d1 create tiviate-sync        # put the database_id it prints in wrangler.toml
npx wrangler d1 execute tiviate-sync --remote --file schema.sql
npx wrangler secret put ID_PEPPER         # a long random value; keep a copy: without it no code finds its setup
npx wrangler deploy
```

Updating a relay that runs already: `npx wrangler d1 execute tiviate-sync --remote --file schema.sql` (it only adds
the tables that are missing), then `npx wrangler deploy`.

Put the address `wrangler deploy` prints in `CloudStore.server` (`CloudSync.kt`). Anyone can run their own copy the
same way.

## Limits of the free plan

100,000 requests a day, and 500 MB in one D1 database (a sealed setup is usually a few to a few dozen KB). A device syncs when the app opens and when it's left (at most every 5 minutes),
so a few thousand households fit. Past the limit the relay answers with an error until the next day; nothing is
charged on the free plan. Workers Paid ($5 a month) raises it to 10 million requests.
