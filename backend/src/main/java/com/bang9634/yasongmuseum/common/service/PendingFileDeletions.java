package com.bang9634.yasongmuseum.common.service;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import lombok.extern.slf4j.Slf4j;

/**
 * Durable queue of files to remove after committed changes.
 *
 * <p>A row is written in the same transaction as the change that stops using the file, so it
 * disappears on rollback and survives a crash after commit. Rows become due only after
 * {@code file.cleanup.delete-delay}, and references are checked again at that point. The delay lets
 * changes that add a reference to the same file (for example a notice or the biography JSON saved
 * right after an image upload) commit before the file is judged unused.
 *
 * <p>Each row is processed in its own transaction under {@code FOR UPDATE SKIP LOCKED}, so
 * concurrent workers never handle the same row at once. Removing a file that is already gone counts
 * as success, which keeps repeated processing harmless.
 */
@Component
@Slf4j
public class PendingFileDeletions {

    static final int MAX_ATTEMPTS = 10;
    private static final int MAX_BACKOFF_MINUTES = 360;
    private static final int BATCH_SIZE = 100;

    private final JdbcTemplate jdbc;
    private final FileStorageService storage;
    private final UploadReferenceChecker references;
    private final TransactionTemplate separateTransaction;
    private final long deleteDelaySeconds;

    public PendingFileDeletions(JdbcTemplate jdbc, FileStorageService storage,
            UploadReferenceChecker references, PlatformTransactionManager transactionManager,
            @Value("${file.cleanup.delete-delay:PT10M}") Duration deleteDelay) {
        if (deleteDelay.isNegative()) {
            throw new IllegalArgumentException("file.cleanup.delete-delay must not be negative");
        }
        this.jdbc = jdbc;
        this.storage = storage;
        this.references = references;
        this.deleteDelaySeconds = deleteDelay.toSeconds();
        this.separateTransaction = new TransactionTemplate(transactionManager);
        this.separateTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Records a deletion as part of the current transaction, due after the delete delay, and returns its id. */
    public long schedule(String url) {
        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO pending_file_deletions (file_url, attempts, next_attempt_at, created_at)
                VALUES (?, 0, NOW() + INTERVAL ? SECOND, NOW())
                """, Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, url);
            statement.setLong(2, deleteDelaySeconds);
            return statement;
        }, keys);
        return keys.getKey().longValue();
    }

    /** Records a deletion in its own transaction, for cleanup that has no surrounding change. */
    public void scheduleSeparately(String url) {
        separateTransaction.executeWithoutResult(status -> schedule(url));
    }

    /** Processes every due row; rows held by another worker are skipped. */
    public void processDue() {
        List<Long> due = jdbc.queryForList("""
            SELECT id FROM pending_file_deletions
            WHERE attempts < ? AND next_attempt_at <= NOW()
            ORDER BY id LIMIT ?
            """, Long.class, MAX_ATTEMPTS, BATCH_SIZE);
        for (Long id : due) {
            try {
                process(id);
            } catch (RuntimeException e) {
                log.warn("Pending file deletion {} could not be processed", id, e);
            }
        }
    }

    /** Tries one deletion in its own transaction; does nothing if the row is gone or locked. */
    public void process(long id) {
        separateTransaction.executeWithoutResult(status -> {
            List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT file_url, attempts FROM pending_file_deletions
                WHERE id = ? FOR UPDATE SKIP LOCKED
                """, id);
            if (rows.isEmpty()) {
                return;
            }
            String url = (String) rows.getFirst().get("file_url");
            int attempts = ((Number) rows.getFirst().get("attempts")).intValue();
            attempt(id, url, attempts);
        });
    }

    private void attempt(long id, String url, int attempts) {
        boolean referenced;
        try {
            referenced = references.isReferencedInCurrentTransaction(url);
        } catch (RuntimeException e) {
            recordFailure(id, url, attempts + 1, "reference check failed");
            return;
        }
        if (referenced) {
            log.info("File is still referenced by other data; keeping {}", url);
            remove(id);
        } else if (storage.deleteIfPresent(url)) {
            remove(id);
        } else {
            recordFailure(id, url, attempts + 1, "file deletion failed");
        }
    }

    private void remove(long id) {
        jdbc.update("DELETE FROM pending_file_deletions WHERE id = ?", id);
    }

    private void recordFailure(long id, String url, int attempts, String reason) {
        int backoffMinutes = Math.min(1 << Math.min(attempts - 1, 30), MAX_BACKOFF_MINUTES);
        jdbc.update("""
            UPDATE pending_file_deletions
            SET attempts = ?, last_error = ?, next_attempt_at = NOW() + INTERVAL ? MINUTE
            WHERE id = ?
            """, attempts, reason, backoffMinutes, id);
        if (attempts >= MAX_ATTEMPTS) {
            log.error("Giving up deleting {} after {} attempts; pending_file_deletions id={} needs manual review",
                url, attempts, id);
        } else {
            log.warn("Deleting {} failed ({}); retry {} in {} minutes", url, reason, attempts, backoffMinutes);
        }
    }
}
