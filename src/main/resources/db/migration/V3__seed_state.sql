-- V3: Track one-time initial catalog seeding so restarts do not re-pull or re-seed
CREATE TABLE IF NOT EXISTS seed_state (
  seed_key VARCHAR(64) PRIMARY KEY,
  source VARCHAR(32) NOT NULL,
  seeded_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
