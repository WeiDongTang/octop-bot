CREATE TABLE IF NOT EXISTS bot_group_people (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  group_id TEXT NOT NULL REFERENCES bot_groups(group_id) ON DELETE CASCADE,
  lynxce_id TEXT NOT NULL,
  user_id INTEGER REFERENCES users(id) ON DELETE CASCADE,
  display_name TEXT NOT NULL DEFAULT '',
  avatar_url TEXT NOT NULL DEFAULT '',
  invited_by INTEGER,
  state TEXT NOT NULL,
  joined_at INTEGER NOT NULL,
  UNIQUE(group_id, lynxce_id)
);
CREATE INDEX IF NOT EXISTS idx_bot_group_people_user ON bot_group_people(user_id, state);
CREATE INDEX IF NOT EXISTS idx_bot_group_people_lynxce ON bot_group_people(lynxce_id, state);

ALTER TABLE bot_group_messages ADD COLUMN sender_user_id INTEGER;
ALTER TABLE bot_group_messages ADD COLUMN mentioned_user_ids TEXT;
ALTER TABLE bot_group_turns ADD COLUMN initiator_user_id INTEGER;
ALTER TABLE bot_groups ADD COLUMN allow_member_invite INTEGER NOT NULL DEFAULT 1;

UPDATE _schema_version SET version = 34;
