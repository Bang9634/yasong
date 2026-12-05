package com.bang9634.yasongmuseum.common.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.bang9634.yasongmuseum.website.exception.FileUploadException;

class TransactionalFileOperationsTest {
    private static final String OLD_URL = "/uploads/exhibitions/old.webp";
    private static final String NEW_URL = "/uploads/exhibitions/exhibition-new.webp";
    private static final MockMultipartFile IMAGE = new MockMultipartFile("image", "new.webp", "image/webp", new byte[] {1});

    private FileStorageService storage;
    private PendingFileDeletions pending;
    private TransactionalFileOperations operations;

    @BeforeEach
    void setUp() {
        storage = mock(FileStorageService.class);
        pending = mock(PendingFileDeletions.class);
        operations = new TransactionalFileOperations(storage, pending);
        when(storage.saveFile(IMAGE, "exhibitions", "exhibition-")).thenReturn(NEW_URL);
        when(storage.saveDocumentFile(IMAGE, "notices", "notice-attachment-")).thenReturn(NEW_URL);
        when(storage.deleteIfPresent(anyString())).thenReturn(true);
        when(pending.schedule(OLD_URL)).thenReturn(7L);
    }

    @AfterEach
    void clearTransaction() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void committedReplacementQueuesThePreviousFileInTheTransactionAndProcessesItAfterCommit() {
        begin();
        assertEquals(NEW_URL, operations.replaceImage(OLD_URL, IMAGE, "exhibitions", "exhibition-"));
        verify(pending).schedule(OLD_URL);
        verify(pending, never()).process(anyLong());

        complete(TransactionSynchronization.STATUS_COMMITTED);

        verify(pending).process(7L);
        verify(storage, never()).deleteIfPresent(anyString());
    }

    @Test
    void rolledBackReplacementRemovesOnlyTheNewFile() {
        begin();
        operations.replaceImage(OLD_URL, IMAGE, "exhibitions", "exhibition-");
        complete(TransactionSynchronization.STATUS_ROLLED_BACK);

        verify(storage).deleteIfPresent(NEW_URL);
        verify(storage, never()).deleteIfPresent(OLD_URL);
        verify(pending, never()).process(anyLong());
    }

    @Test
    void newFileThatCannotBeRemovedOnRollbackIsQueuedSeparately() {
        when(storage.deleteIfPresent(NEW_URL)).thenReturn(false);
        begin();
        operations.storeImage(IMAGE, "exhibitions", "exhibition-");
        complete(TransactionSynchronization.STATUS_ROLLED_BACK);

        verify(pending).scheduleSeparately(NEW_URL);
    }

    @Test
    void rolledBackDocumentUploadRemovesTheStoredDocument() {
        begin();
        assertEquals(NEW_URL, operations.storeDocument(IMAGE, "notices", "notice-attachment-"));
        complete(TransactionSynchronization.STATUS_ROLLED_BACK);

        verify(storage).deleteIfPresent(NEW_URL);
    }

    @Test
    void unknownOutcomeRemovesNothingAndLeavesTheQueuedRowToTheRetryJob() {
        begin();
        operations.replaceImage(OLD_URL, IMAGE, "exhibitions", "exhibition-");
        complete(TransactionSynchronization.STATUS_UNKNOWN);

        verify(storage, never()).deleteIfPresent(anyString());
        verify(pending, never()).process(anyLong());
    }

    @Test
    void failureWhileProcessingAfterCommitDoesNotEscapeTheCallback() {
        doThrow(new IllegalStateException("database unavailable")).when(pending).process(7L);
        begin();
        operations.deleteAfterCommit(OLD_URL);

        assertDoesNotThrow(() -> complete(TransactionSynchronization.STATUS_COMMITTED));
    }

    @Test
    void rejectedReplacementQueuesNothing() {
        when(storage.saveFile(IMAGE, "exhibitions", "exhibition-")).thenThrow(new FileUploadException("invalid"));
        begin();
        assertThrows(FileUploadException.class, () ->
            operations.replaceImage(OLD_URL, IMAGE, "exhibitions", "exhibition-"));

        assertTrue(TransactionSynchronizationManager.getSynchronizations().isEmpty());
        verifyNoInteractions(pending);
    }

    @Test
    void fileChangesOutsideATransactionAreRejectedBeforeAnythingIsStored() {
        assertThrows(IllegalStateException.class, () ->
            operations.replaceImage(OLD_URL, IMAGE, "exhibitions", "exhibition-"));
        assertThrows(IllegalStateException.class, () -> operations.deleteAfterCommit(OLD_URL));

        verifyNoInteractions(storage, pending);
    }

    @Test
    void replacingAMissingReferenceQueuesNoDeletion() {
        begin();
        operations.replaceImage(null, IMAGE, "exhibitions", "exhibition-");

        verifyNoInteractions(pending);
    }

    private static void begin() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
    }

    private static void complete(int status) {
        var synchronizations = TransactionSynchronizationManager.getSynchronizations();
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);
        synchronizations.forEach(synchronization -> synchronization.afterCompletion(status));
    }
}
