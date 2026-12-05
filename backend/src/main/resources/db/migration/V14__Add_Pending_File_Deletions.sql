-- Files scheduled for removal after a committed change.
-- Rows are written in the same transaction as the change, so a rollback discards them
-- and a crash after commit leaves them for the retry job.
CREATE TABLE IF NOT EXISTS pending_file_deletions (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    file_url VARCHAR(1000) NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME NOT NULL,
    last_error VARCHAR(500) NULL,
    created_at DATETIME NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_pending_file_deletions_due
    ON pending_file_deletions(attempts, next_attempt_at);
