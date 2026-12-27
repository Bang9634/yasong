package com.bang9634.yasongmuseum.common.service;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import com.bang9634.yasongmuseum.contest.entity.Contest;
import com.bang9634.yasongmuseum.contest.repository.ContestRepository;
import com.bang9634.yasongmuseum.contest.service.ContestService;
import com.bang9634.yasongmuseum.exhibition.dto.CreateExhibitionRequest;
import com.bang9634.yasongmuseum.exhibition.entity.ExhibitionType;
import com.bang9634.yasongmuseum.exhibition.service.ExhibitionService;

/** Verifies upload compensation and the durable deletion retry queue against real MySQL. */
@SpringBootTest(properties = {"spring.profiles.active=prod", "file.cleanup.scheduler-enabled=false"})
@EnabledIfEnvironmentVariable(named = "FILE_INTEGRATION_TESTS", matches = "true")
class FileCleanupIntegrationTest {
    private static final Path UPLOADS = createUploadDirectory();
    private static final LocalDateTime START = LocalDateTime.of(2030, 1, 1, 0, 0);

    @Autowired ExhibitionService exhibitions;
    @Autowired ContestService contests;
    @Autowired ContestRepository contestRepository;
    @Autowired PendingFileDeletions pending;
    @Autowired TransactionTemplate transactions;
    @Autowired JdbcTemplate jdbc;

    @DynamicPropertySource
    static void requireDisposableDatabase(DynamicPropertyRegistry properties) {
        String url = System.getenv("DB_URL");
        if (url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/(yasongmuseum_ci|yasong_file_test_[a-zA-Z0-9_]+)(\\?.*)?")) {
            throw new IllegalStateException("File integration tests require a loopback disposable test database.");
        }
        properties.add("file.upload.dir", UPLOADS::toString);
    }

    @BeforeEach
    void emptyUploadDirectory() throws IOException {
        try (var paths = Files.walk(UPLOADS)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                if (!path.equals(UPLOADS)) Files.delete(path);
            }
        }
    }

    @AfterEach
    void cleanFixtures() {
        jdbc.update("DELETE FROM exhibitions WHERE title LIKE 'file-test-%'");
        jdbc.update("DELETE FROM contests WHERE title LIKE 'file-test-%'");
        jdbc.update("DELETE FROM pending_file_deletions WHERE file_url LIKE '%cleanup-test-%'");
    }

    @Test
    void failedCommitOfACreationRemovesTheStoredFile() {
        assertThrows(DataAccessException.class, () -> exhibitions.createExhibition(
            new CreateExhibitionRequest("file-test-" + "x".repeat(300), "장소", "설명", ExhibitionType.GENERAL, START, START.plusDays(1)),
            image("poster.webp")));

        assertEquals(List.of(), files("exhibitions"));
    }

    @Test
    void rolledBackAttachmentUploadRemovesTheStoredDocument() {
        Long contestId = seedContest();

        transactions.executeWithoutResult(status -> {
            contests.uploadAttachment(contestId, UploadFixtures.pdfUpload("file", "안내.pdf"));
            status.setRollbackOnly();
        });

        assertEquals(List.of(), files(AttachmentStorage.CONTEST_DIRECTORY));
        assertEquals(List.of(), files("contests"));
    }

    @Test
    void committedDeletionRemovesTheFileOnceDueAndLeavesNoQueuedRow() {
        String url = seedFile("exhibitions");
        Long id = seedExhibition(url);

        exhibitions.deleteExhibition(id);
        pending.processDue();
        assertTrue(Files.exists(path(url)), "Not deleted before the delete delay has passed");
        assertEquals(1, queued(url).size());

        makeDue(url);
        pending.processDue();

        assertFalse(Files.exists(path(url)));
        assertTrue(queued(url).isEmpty());
    }

    @Test
    void rolledBackDeletionKeepsTheFileAndDiscardsTheQueuedRow() {
        String url = seedFile("exhibitions");
        Long id = seedExhibition(url);

        transactions.executeWithoutResult(status -> {
            exhibitions.deleteExhibition(id);
            assertEquals(1, queued(url).size(), "Deletion is queued inside the transaction");
            status.setRollbackOnly();
        });

        assertTrue(Files.exists(path(url)));
        assertTrue(queued(url).isEmpty());
    }

    @Test
    void failedDeletionIsRecordedAndRetriedOnceDue() throws IOException {
        String url = seedUndeletable("exhibitions");
        Long id = seedExhibition(url);

        exhibitions.deleteExhibition(id);
        makeDue(url);
        pending.processDue();

        Map<String, Object> row = queued(url).getFirst();
        assertEquals(1, ((Number) row.get("attempts")).intValue());
        assertEquals("file deletion failed", row.get("last_error"));
        assertTrue(Files.exists(path(url)));

        pending.processDue();
        assertEquals(1, ((Number) queued(url).getFirst().get("attempts")).intValue(), "Not retried before backoff expires");

        makeDeletable(url);
        makeDue(url);
        pending.processDue();

        assertFalse(Files.exists(path(url)));
        assertTrue(queued(url).isEmpty());
    }

    @Test
    void rowsLeftByARestartAreProcessedAndStillReferencedFilesAreKept() {
        String orphaned = seedFile("exhibitions");
        String stillUsed = seedFile("exhibitions");
        seedExhibition(stillUsed);
        transactions.executeWithoutResult(status -> {
            pending.schedule(orphaned);
            pending.schedule(stillUsed);
        });
        makeDue(orphaned);
        makeDue(stillUsed);

        pending.processDue();

        assertFalse(Files.exists(path(orphaned)));
        assertTrue(Files.exists(path(stillUsed)));
        assertTrue(queued(orphaned).isEmpty());
        assertTrue(queued(stillUsed).isEmpty());
    }

    @Test
    void aRowHeldByAnotherWorkerIsSkippedInsteadOfProcessedTwice() throws Exception {
        String url = seedFile("exhibitions");
        long id = transactions.execute(status -> pending.schedule(url));
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var holder = executor.submit(() -> transactions.executeWithoutResult(status -> {
                jdbc.queryForList("SELECT id FROM pending_file_deletions WHERE id = ? FOR UPDATE", id);
                locked.countDown();
                await(release);
            }));
            assertTrue(locked.await(30, TimeUnit.SECONDS));

            pending.process(id);
            assertTrue(Files.exists(path(url)), "Locked row must be left to the worker holding it");
            assertEquals(1, queued(url).size());

            release.countDown();
            holder.get(30, TimeUnit.SECONDS);
            pending.process(id);

            assertFalse(Files.exists(path(url)));
            assertTrue(queued(url).isEmpty());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void retriesStopAfterTheAttemptLimitAndKeepTheRowForReview() {
        String url = seedUndeletable("exhibitions");
        transactions.executeWithoutResult(status -> pending.schedule(url));
        jdbc.update("UPDATE pending_file_deletions SET attempts = ? WHERE file_url = ?",
            PendingFileDeletions.MAX_ATTEMPTS - 1, url);
        makeDue(url);

        pending.processDue();
        assertEquals(PendingFileDeletions.MAX_ATTEMPTS, ((Number) queued(url).getFirst().get("attempts")).intValue());

        makeDue(url);
        pending.processDue();

        assertEquals(PendingFileDeletions.MAX_ATTEMPTS, ((Number) queued(url).getFirst().get("attempts")).intValue());
        assertTrue(Files.exists(path(url)));
    }

    private Long seedExhibition(String imageUrl) {
        return transactions.execute(status -> {
            jdbc.update("""
                INSERT INTO exhibitions (title, location, image_url, description, exhibition_type, start_date, end_date, created_at, updated_at)
                VALUES (?, '장소', ?, '설명', 'GENERAL', NOW(), NOW(), NOW(), NOW())
                """, "file-test-" + UUID.randomUUID(), imageUrl);
            return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        });
    }

    private Long seedContest() {
        return contestRepository.save(Contest.builder()
            .title("file-test-" + UUID.randomUUID())
            .location("장소")
            .imageUrl("/uploads/contests/none.webp")
            .host("주최")
            .description("설명")
            .announcementUrl("https://example.com/notice")
            .startDate(START)
            .endDate(START.plusDays(10))
            .build()).getId();
    }

    private List<Map<String, Object>> queued(String url) {
        return jdbc.queryForList("SELECT attempts, last_error FROM pending_file_deletions WHERE file_url = ?", url);
    }

    private void makeDue(String url) {
        jdbc.update("UPDATE pending_file_deletions SET next_attempt_at = NOW() - INTERVAL 1 MINUTE WHERE file_url = ?", url);
    }

    private static String seedFile(String subDir) {
        String name = "cleanup-test-" + UUID.randomUUID() + ".webp";
        try {
            Files.createDirectories(UPLOADS.resolve(subDir));
            Files.write(UPLOADS.resolve(subDir).resolve(name), new byte[] {1});
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return "/uploads/" + subDir + "/" + name;
    }

    /** A non-empty directory at the file path makes deletion fail until it is emptied. */
    private static String seedUndeletable(String subDir) {
        String url = "/uploads/" + subDir + "/cleanup-test-" + UUID.randomUUID() + ".webp";
        try {
            Files.createDirectories(path(url));
            Files.write(path(url).resolve("blocker"), new byte[] {1});
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return url;
    }

    private static void makeDeletable(String url) throws IOException {
        Files.delete(path(url).resolve("blocker"));
    }

    private static MockMultipartFile image(String name) {
        return UploadFixtures.webpUpload("image", name);
    }

    private static Path path(String url) {
        return UPLOADS.resolve(url.substring("/uploads/".length()));
    }

    private static List<String> files(String subDir) {
        Path dir = UPLOADS.resolve(subDir);
        if (!Files.exists(dir)) return List.of();
        try (var stream = Files.list(dir)) {
            return stream.map(p -> p.getFileName().toString()).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) throw new IllegalStateException("Timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static Path createUploadDirectory() {
        try {
            return Files.createTempDirectory("yasong-cleanup-test-");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
