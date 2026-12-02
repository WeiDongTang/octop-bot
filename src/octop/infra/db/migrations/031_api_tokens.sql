-- Personal API tokens: scripts and other apps call the /api/v1 surface as
-- their owner. Only a SHA-256 hash of the secret part is stored.
CREATE TABLE IF NOT EXISTS api_tokens (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  token_id TEXT NOT NULL UNIQUE,
  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  name TEXT NOT NULL,
  secret_hash TEXT NOT NULL,
  scopes TEXT NOT NULL,
  agent_ids TEXT,
  expires_at INTEGER,
  last_used_at INTEGER,
  paused INTEGER NOT NULL DEFAULT 0,
  revoked_at INTEGER,
  created_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_api_tokens_user ON api_tokens(user_id);

UPDATE _schema_version SET version = 31;
