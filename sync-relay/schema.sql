-- Tiviate's sync relay: one row per sync code. Nothing in it says whose a code is or what the setup holds.
CREATE TABLE IF NOT EXISTS setups (
  id TEXT PRIMARY KEY,   -- SHA-256 of the token the app makes from the code (the code itself never leaves the device)
  rev INTEGER NOT NULL,  -- the version, for If-Match
  data BLOB,             -- the setup as the app sealed it (AES-256-GCM); NULL once deleted or moved to a new code
  seen INTEGER NOT NULL  -- last write or daily read (ms), for the 180-day clean-up
);
CREATE INDEX IF NOT EXISTS setups_seen ON setups (seen);

-- One-time link codes: a sync code sealed on the device with a key made from a short link code. Read once, then deleted;
-- kept 10 minutes at most (the daily clean-up takes what nobody read).
CREATE TABLE IF NOT EXISTS links (
  id TEXT PRIMARY KEY,      -- HMAC (or SHA-256) of the token the app makes from the link code
  data BLOB NOT NULL,       -- the sync code as the app sealed it (AES-256-GCM)
  expires INTEGER NOT NULL  -- ms; after this it can't be read
);
