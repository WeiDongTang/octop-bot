-- Daily health totals a phone shares so the user's Chief can check in on them.
CREATE TABLE IF NOT EXISTS user_health_days (
  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  day TEXT NOT NULL,
  metrics TEXT NOT NULL,
  source TEXT NOT NULL,
  timezone TEXT NOT NULL,
  updated_at INTEGER NOT NULL,
  PRIMARY KEY (user_id, day)
);

UPDATE _schema_version SET version = 31;
