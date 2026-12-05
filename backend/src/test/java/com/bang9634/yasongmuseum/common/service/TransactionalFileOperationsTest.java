package com.bang9634.yasongmuseum.common.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.bang9634.yasongmuseum.website.exception.FileUploadException;

class TransactionalFileOperationsTest {
    private static final String OLD_URL = "/uploads/exhibitions/old.webp";

    @TempDir Path uploads;
    private TransactionalFileOperations operations;
    private UploadReferenceChecker references;

    @BeforeEach
    void setUp() throws IOException {
        var storage = new FileStorageService(new UploadStoragePaths(uploads.toString()));
        references = mock(UploadReferenceChecker.class);
        operations = new TransactionalFileOperations(storage, references);
        Files.createDirectories(uploads.resolve("exhibitions"));
        Files.write(uploads.resolve("exhibitions/old.webp"), new byte[] {1});
    }

    @AfterEach
    void clearTransaction() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void committedReplacementRemovesOnlyThePreviousFile() {
        begin();
        String url = operations.replaceImage(OLD_URL, image("new.webp"), "exhibitions", "exhibition-");
        complete(TransactionSynchronization.STATUS_COMMITTED);

        assertEquals(List.of(fileName(url)), files());
    }

    @Test
    void rolledBackReplacementKeepsThePreviousFileAndRemovesTheNewOne() {
        begin();
        operations.replaceImage(OLD_URL, image("new.webp"), "exhibitions", "exhibition-");
        complete(TransactionSynchronization.STATUS_ROLLED_BACK);

        assertEquals(List.of("old.webp"), files());
    }

    @Test
    void unknownOutcomeKeepsBothFilesBecauseEitherMayBeReferenced() {
        begin();
        String url = operations.replaceImage(OLD_URL, image("new.webp"), "exhibitions", "exhibition-");
        complete(TransactionSynchronization.STATUS_UNKNOWN);

        assertEquals(Stream.of("old.webp", fileName(url)).sorted().toList(), files());
    }

    @Test
    void rejectedReplacementLeavesThePreviousFileAndSchedulesNothing() {
        begin();
        assertThrows(FileUploadException.class, () ->
            operations.replaceImage(OLD_URL, image("payload.txt"), "exhibitions", "exhibition-"));

        assertTrue(TransactionSynchronizationManager.getSynchronizations().isEmpty());
        complete(TransactionSynchronization.STATUS_COMMITTED);
        assertEquals(List.of("old.webp"), files());
    }

    @Test
    void fileChangesOutsideATransactionAreRejectedBeforeAnythingIsStored() {
        assertThrows(IllegalStateException.class, () ->
            operations.replaceImage(OLD_URL, image("new.webp"), "exhibitions", "exhibition-"));
        assertThrows(IllegalStateException.class, () -> operations.deleteAfterCommit(OLD_URL));

        assertEquals(List.of("old.webp"), files());
    }

    @Test
    void replacingAMissingReferenceSchedulesNoDeletion() {
        begin();
        String url = operations.replaceImage(null, image("new.webp"), "exhibitions", "exhibition-");

        assertEquals(1, TransactionSynchronizationManager.getSynchronizations().size());
        complete(TransactionSynchronization.STATUS_COMMITTED);
        assertEquals(Stream.of("old.webp", fileName(url)).sorted().toList(), files());
    }

    @Test
    void committedDeletionKeepsAFileThatOtherDataStillReferences() {
        when(references.isReferenced(OLD_URL)).thenReturn(true);
        begin();
        String url = operations.replaceImage(OLD_URL, image("new.webp"), "exhibitions", "exhibition-");
        complete(TransactionSynchronization.STATUS_COMMITTED);

        assertEquals(Stream.of("old.webp", fileName(url)).sorted().toList(), files());
    }

    @Test
    void committedDeletionKeepsTheFileWhenReferencesCannotBeChecked() {
        when(references.isReferenced(OLD_URL)).thenThrow(new IllegalStateException("database unavailable"));
        begin();
        operations.deleteAfterCommit(OLD_URL);
        complete(TransactionSynchronization.STATUS_COMMITTED);

        assertEquals(List.of("old.webp"), files());
    }

    @Test
    void rolledBackDeletionDoesNotEvenCheckReferences() {
        begin();
        operations.deleteAfterCommit(OLD_URL);
        complete(TransactionSynchronization.STATUS_ROLLED_BACK);

        assertEquals(List.of("old.webp"), files());
        verifyNoInteractions(references);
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

    private static MockMultipartFile image(String name) {
        return new MockMultipartFile("image", name, "image/webp", new byte[] {2});
    }

    private static String fileName(String url) {
        return url.substring(url.lastIndexOf('/') + 1);
    }

    private List<String> files() {
        try (var stream = Files.list(uploads.resolve("exhibitions"))) {
            return stream.map(path -> path.getFileName().toString()).sorted().toList();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
