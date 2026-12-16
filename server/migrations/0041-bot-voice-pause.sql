ALTER TABLE bots ADD COLUMN IF NOT EXISTS voice_pause_ms integer
  CHECK (voice_pause_ms BETWEEN 300 AND 3000);
