-- Condiment Reports: reports sent from the patcher ("Report mod..." on a mod's page, "Report a problem..." in Tools).
-- The review app on the maintainer's PC downloads each report and its logs; the logs are then deleted here, and the
-- report stays only as a record the player can follow in "My reports" (status and reply) until it expires:
-- KEEP_CLOSED_DAYS after it's resolved or closed, KEEP_DAYS after it was sent at most (worker.js).
-- The patcher's install id and the sender's IP address are stored only as salted SHA-256 hashes.
CREATE TABLE IF NOT EXISTS reports (
  id      TEXT    PRIMARY KEY,           -- random UUID
  at      INTEGER NOT NULL,              -- sent, ms since 1970
  kind    TEXT    NOT NULL,              -- broken | malicious | other (a mod) | problem (not about one mod)
  mod     TEXT    NOT NULL DEFAULT '',   -- "<list>:<id>", '' for a problem report
  name    TEXT    NOT NULL DEFAULT '',   -- the mod's name as the list shows it
  version TEXT    NOT NULL DEFAULT '',
  list    TEXT    NOT NULL DEFAULT '',   -- the list's web page (tells custom lists apart)
  game    TEXT    NOT NULL DEFAULT '',   -- the player's game build
  patcher TEXT    NOT NULL DEFAULT '',   -- the patcher's version
  subject TEXT    NOT NULL DEFAULT '',
  text    TEXT    NOT NULL DEFAULT '',   -- the body
  logs    INTEGER NOT NULL DEFAULT 0,    -- size of the logs zip (KV logs:<id>), 0 = none or already deleted
  who     TEXT    NOT NULL,              -- salted hash of the patcher's random install id
  ip      TEXT    NOT NULL,              -- salted hash of the sender's IP address
  status  TEXT    NOT NULL DEFAULT 'new',-- new | looking | resolved | dismissed
  reply   TEXT    NOT NULL DEFAULT '',   -- the maintainer's reply, shown to the player
  updated INTEGER NOT NULL DEFAULT 0,    -- last status or reply change
  pulled  INTEGER NOT NULL DEFAULT 0,    -- 1 once the review app has downloaded it
  closed  INTEGER                        -- when it was resolved or dismissed
);
CREATE INDEX IF NOT EXISTS reports_who ON reports (who);
CREATE TABLE IF NOT EXISTS hits (        -- requests per address per hour, for the rate limits
  ip   TEXT    NOT NULL,
  hour INTEGER NOT NULL,
  n    INTEGER NOT NULL,
  PRIMARY KEY (ip, hour)
);
