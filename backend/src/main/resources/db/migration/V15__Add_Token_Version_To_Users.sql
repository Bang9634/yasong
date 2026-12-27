-- Per-account counter embedded in issued tokens.
-- Incrementing it invalidates every token issued before the change.
ALTER TABLE users
    ADD COLUMN token_version INT NOT NULL DEFAULT 0;
