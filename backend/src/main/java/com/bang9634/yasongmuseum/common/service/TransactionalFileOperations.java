package com.bang9634.yasongmuseum.common.service;

import java.util.Objects;

import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Ties physical file changes to the outcome of the surrounding database transaction.
 *
 * <p>A database rollback does not undo filesystem work, so callers store the new file first,
 * change the DB reference, and let this class finish the file side once the outcome is known:
 * <ul>
 *   <li>committed: files scheduled with {@link #deleteAfterCommit(String)} are removed unless
 *       committed data still refers to them (a shared or embedded file is kept);</li>
 *   <li>rolled back: files stored in this transaction are removed;</li>
 *   <li>unknown outcome: nothing is removed immediately, because either reference may be live.</li>
 * </ul>
 *
 * <p>Deletions are recorded in {@link PendingFileDeletions} inside the transaction. A failed
 * deletion, or one interrupted by a restart after commit, is retried by {@link FileCleanupScheduler}.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class TransactionalFileOperations {

    private final FileStorageService fileStorageService;
    private final PendingFileDeletions pendingDeletions;

    /** Validates and stores an image that is removed again unless the transaction commits. */
    public String storeImage(MultipartFile file, String subDir, String prefix) {
        requireTransaction();
        return removeOnRollback(fileStorageService.saveFile(file, subDir, prefix));
    }

    /** Validates and stores a document attachment that is removed again unless the transaction commits. */
    public String storeDocument(MultipartFile file, String subDir, String prefix) {
        requireTransaction();
        return removeOnRollback(fileStorageService.saveDocumentFile(file, subDir, prefix));
    }

    /** Removes a file only after the surrounding transaction has committed. */
    public void deleteAfterCommit(String url) {
        if (url == null || url.isBlank()) {
            return;
        }
        requireTransaction();
        long id = pendingDeletions.schedule(url);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_COMMITTED) {
                    try {
                        pendingDeletions.process(id);
                    } catch (RuntimeException e) {
                        log.warn("Deleting {} after commit failed; it stays queued for retry", url, e);
                    }
                } else if (status == STATUS_UNKNOWN) {
                    log.warn("Transaction outcome unknown; deletion of {} is left to the retry job", url);
                }
            }
        });
    }

    /**
     * Stores a replacement image and schedules the previous one for removal after commit.
     * The caller must point the DB reference at the returned URL in the same transaction.
     */
    public String replaceImage(String previousUrl, MultipartFile file, String subDir, String prefix) {
        String url = storeImage(file, subDir, prefix);
        if (!Objects.equals(previousUrl, url)) {
            deleteAfterCommit(previousUrl);
        }
        return url;
    }

    private String removeOnRollback(String url) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    discardNewFile(url);
                } else if (status == STATUS_UNKNOWN) {
                    log.warn("Transaction outcome unknown; keeping newly stored file {}", url);
                }
            }
        });
        return url;
    }

    private void discardNewFile(String url) {
        if (fileStorageService.deleteIfPresent(url)) {
            return;
        }
        try {
            pendingDeletions.scheduleSeparately(url);
        } catch (RuntimeException e) {
            log.error("Could not remove or queue unused file {}", url, e);
        }
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("File changes must run inside a read-write transaction");
        }
    }
}
