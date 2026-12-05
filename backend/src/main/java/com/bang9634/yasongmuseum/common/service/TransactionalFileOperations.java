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
 *   <li>rolled back: files created by {@link #storeImage} in this transaction are removed;</li>
 *   <li>unknown outcome: nothing is removed, because either reference may be live.</li>
 * </ul>
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class TransactionalFileOperations {

    private final FileStorageService fileStorageService;
    private final UploadReferenceChecker referenceChecker;

    /** Validates and stores an image that is removed again unless the transaction commits. */
    public String storeImage(MultipartFile file, String subDir, String prefix) {
        requireTransaction();
        String url = fileStorageService.saveFile(file, subDir, prefix);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    fileStorageService.deleteFile(url);
                } else if (status == STATUS_UNKNOWN) {
                    log.warn("Transaction outcome unknown; keeping newly stored file {}", url);
                }
            }
        });
        return url;
    }

    /** Removes a file only after the surrounding transaction has committed. */
    public void deleteAfterCommit(String url) {
        if (url == null || url.isBlank()) {
            return;
        }
        requireTransaction();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_COMMITTED) {
                    deleteIfUnreferenced(url);
                } else if (status == STATUS_UNKNOWN) {
                    log.warn("Transaction outcome unknown; keeping previous file {}", url);
                }
            }
        });
    }

    private void deleteIfUnreferenced(String url) {
        boolean referenced;
        try {
            referenced = referenceChecker.isReferenced(url);
        } catch (RuntimeException e) {
            log.warn("Could not check references; keeping file {}", url, e);
            return;
        }
        if (referenced) {
            log.info("File is still referenced by other data; keeping {}", url);
            return;
        }
        fileStorageService.deleteFile(url);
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

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("File changes must run inside a read-write transaction");
        }
    }
}
