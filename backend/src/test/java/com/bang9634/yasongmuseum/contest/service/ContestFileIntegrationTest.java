package com.bang9634.yasongmuseum.contest.service;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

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

import com.bang9634.yasongmuseum.common.service.AttachmentStorage;
import com.bang9634.yasongmuseum.common.service.PendingFileDeletions;
import com.bang9634.yasongmuseum.common.service.UploadFixtures;
import com.bang9634.yasongmuseum.contest.dto.UpdateContestRequest;
import com.bang9634.yasongmuseum.contest.entity.Contest;
import com.bang9634.yasongmuseum.contest.entity.ContestAttachment;
import com.bang9634.yasongmuseum.contest.repository.ContestRepository;
import com.bang9634.yasongmuseum.website.exception.FileUploadException;

/** Verifies contest image and attachment files against real MySQL commits and rollbacks. */
@SpringBootTest(properties = {"spring.profiles.active=prod", "file.cleanup.scheduler-enabled=false"})
@EnabledIfEnvironmentVariable(named = "FILE_INTEGRATION_TESTS", matches = "true")
class ContestFileIntegrationTest {
    private static final Path UPLOADS = createUploadDirectory();
    private static final LocalDateTime START = LocalDateTime.of(2030, 1, 1, 0, 0);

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
        jdbc.update("DELETE FROM contests WHERE title LIKE 'file-test-%'");
        jdbc.update("DELETE FROM exhibitions WHERE title LIKE 'file-test-%'");
        jdbc.update("DELETE FROM update_logs WHERE title LIKE 'file-test-%'");
        jdbc.update("DELETE FROM pending_file_deletions");
    }

    @Test
    void replacingTheImageRemovesOnlyThePreviousImageAfterCommit() {
        String oldUrl = seedFile("contest-");
        String attachmentUrl = seedFile("contest-attachment-");
        Long id = seedContest(oldUrl, attachmentUrl);

        String newUrl = transactions.execute(status -> {
            String url = contests.updateContest(id, request("file-test-updated"), image()).getImageUrl();
            assertTrue(Files.exists(path(oldUrl)), "Previous image must remain until commit");
            return url;
        });

        assertEquals(newUrl, contestImage(id));
        flushDeletions();
        assertEquals(sorted(newUrl, attachmentUrl), files());
    }

    @Test
    void failedCommitKeepsThePreviousImageAndRemovesTheNewOne() {
        String oldUrl = seedFile("contest-");
        String attachmentUrl = seedFile("contest-attachment-");
        Long id = seedContest(oldUrl, attachmentUrl);

        assertThrows(DataAccessException.class, () ->
            contests.updateContest(id, request("file-test-" + "x".repeat(300)), image()));

        assertEquals(oldUrl, contestImage(id));
        assertEquals(sorted(oldUrl, attachmentUrl), files());
    }

    @Test
    void deletingAContestRemovesItsImageAndAttachmentsAfterCommit() {
        String imageUrl = seedFile("contest-");
        String attachmentUrl = seedFile("contest-attachment-");
        String unrelatedUrl = seedFile("contest-");
        Long id = seedContest(imageUrl, attachmentUrl);
        seedContest(unrelatedUrl);

        transactions.executeWithoutResult(status -> {
            contests.deleteContest(id);
            assertTrue(Files.exists(path(imageUrl)), "Files must remain until the deletion commits");
        });

        assertFalse(contestRepository.existsById(id));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM contest_attachments WHERE contest_id = ?", Integer.class, id));
        flushDeletions();
        assertEquals(sorted(unrelatedUrl), files());
    }

    @Test
    void rolledBackDeletionKeepsEveryFile() {
        String imageUrl = seedFile("contest-");
        String attachmentUrl = seedFile("contest-attachment-");
        Long id = seedContest(imageUrl, attachmentUrl);

        transactions.executeWithoutResult(status -> {
            contests.deleteContest(id);
            status.setRollbackOnly();
        });

        assertTrue(contestRepository.existsById(id));
        assertEquals(sorted(imageUrl, attachmentUrl), files());
    }

    @Test
    void filesStillReferencedElsewhereAreKeptAfterReplacementAndDeletion() {
        String sharedWithExhibition = seedFile("contest-");
        String embeddedInText = seedFile("contest-");
        Long replaced = seedContest(sharedWithExhibition);
        Long deleted = seedContest(embeddedInText);
        jdbc.update("""
            INSERT INTO exhibitions (title, location, image_url, description, exhibition_type, start_date, end_date, created_at, updated_at)
            VALUES ('file-test-shared', '장소', ?, '설명', 'GENERAL', NOW(), NOW(), NOW(), NOW())
            """, sharedWithExhibition);
        jdbc.update("""
            INSERT INTO update_logs (title, version, update_date, content, created_at, updated_at)
            VALUES ('file-test-embedded', 'test', CURDATE(), ?, NOW(), NOW())
            """, "<p><img src=\"" + embeddedInText + "\"></p>");

        String newUrl = contests.updateContest(replaced, request("file-test-updated"), image()).getImageUrl();
        contests.deleteContest(deleted);
        flushDeletions();

        assertEquals(sorted(sharedWithExhibition, embeddedInText, newUrl), files());
    }

    @Test
    void attachmentContentTypeIsDeterminedFromTheVerifiedFileNotTheClient() {
        String imageUrl = seedFile("contest-");
        Long id = seedContest(imageUrl);

        var upload = new MockMultipartFile("file", "안내.pdf", "text/html", UploadFixtures.pdf());
        var response = contests.uploadAttachment(id, upload);

        assertEquals("application/pdf", response.getContentType());
        assertEquals("application/pdf", jdbc.queryForObject(
            "SELECT content_type FROM contest_attachments WHERE id = ?", String.class, response.getId()));
    }

    @Test
    void attachmentWhoseContentDoesNotMatchItsExtensionIsRejectedBeforeStorage() {
        String imageUrl = seedFile("contest-");
        Long id = seedContest(imageUrl);

        var upload = new MockMultipartFile("file", "안내.pdf", "application/pdf", "<html></html>".getBytes());
        assertThrows(FileUploadException.class,
            () -> contests.uploadAttachment(id, upload));

        assertEquals(sorted(imageUrl), files());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM contest_attachments WHERE contest_id = ?", Integer.class, id));
    }

    @Test
    void uploadedAttachmentIsStoredInThePrivateDirectoryAndRemovedAfterItsDeletionCommits() {
        String imageUrl = seedFile("contest-");
        Long id = seedContest(imageUrl);

        var response = contests.uploadAttachment(id, UploadFixtures.pdfUpload("file", "안내.pdf"));
        String stored = jdbc.queryForObject(
            "SELECT file_url FROM contest_attachments WHERE id = ?", String.class, response.getId());

        assertTrue(stored.startsWith("/uploads/" + AttachmentStorage.CONTEST_DIRECTORY + "/"
            + AttachmentStorage.CONTEST_PREFIX), stored);
        assertTrue(Files.isRegularFile(path(stored)));
        assertEquals(sorted(imageUrl), files(), "The public contest directory receives no attachment");

        transactions.executeWithoutResult(status -> contests.deleteAttachment(id, response.getId()));
        assertTrue(Files.exists(path(stored)), "Kept until the queued deletion is due");
        flushDeletions();

        assertFalse(Files.exists(path(stored)));
        assertEquals(sorted(imageUrl), files());
    }

    @Test
    void deletingAContestRemovesAttachmentsFromBothStorageLocations() {
        String imageUrl = seedFile("contest-");
        String legacyAttachment = seedFile("contest-attachment-");
        Long id = seedContest(imageUrl, legacyAttachment);
        String privateAttachment = jdbc.queryForObject("SELECT file_url FROM contest_attachments WHERE id = ?",
            String.class, contests.uploadAttachment(id, UploadFixtures.pdfUpload("file", "안내.pdf")).getId());

        contests.deleteContest(id);
        flushDeletions();

        assertFalse(Files.exists(path(privateAttachment)));
        assertFalse(Files.exists(path(legacyAttachment)));
        assertEquals(List.of(), files());
    }

    /** Makes every queued deletion due and runs the job the scheduler would run. */
    private void flushDeletions() {
        jdbc.update("UPDATE pending_file_deletions SET next_attempt_at = NOW() - INTERVAL 1 SECOND");
        pending.processDue();
    }

    private Long seedContest(String imageUrl, String... attachmentUrls) {
        return transactions.execute(status -> {
            Contest contest = Contest.builder()
                .title("file-test-" + UUID.randomUUID())
                .location("장소")
                .imageUrl(imageUrl)
                .host("주최")
                .description("설명")
                .announcementUrl("https://example.com/notice")
                .startDate(START)
                .endDate(START.plusDays(10))
                .build();
            for (String url : attachmentUrls) {
                contest.getAttachments().add(ContestAttachment.builder()
                    .contest(contest)
                    .fileName("안내.pdf")
                    .fileUrl(url)
                    .fileSize(1L)
                    .contentType("application/pdf")
                    .build());
            }
            return contestRepository.save(contest).getId();
        });
    }

    private static UpdateContestRequest request(String title) {
        return new UpdateContestRequest(title, "장소", "주최", "설명", "https://example.com/notice", START, START.plusDays(10));
    }

    private String contestImage(Long id) {
        return jdbc.queryForObject("SELECT image_url FROM contests WHERE id = ?", String.class, id);
    }

    private static String seedFile(String prefix) {
        String name = prefix + "seed-" + UUID.randomUUID() + ".webp";
        try {
            Files.createDirectories(UPLOADS.resolve("contests"));
            Files.write(UPLOADS.resolve("contests").resolve(name), new byte[] {1});
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return "/uploads/contests/" + name;
    }

    private static MockMultipartFile image() {
        return UploadFixtures.webpUpload("image", "poster.webp");
    }

    private static Path path(String url) {
        return UPLOADS.resolve(url.substring("/uploads/".length()));
    }

    private static List<String> sorted(String... urls) {
        return Stream.of(urls).map(url -> url.substring(url.lastIndexOf('/') + 1)).sorted().toList();
    }

    private static List<String> files() {
        try (var stream = Files.list(UPLOADS.resolve("contests"))) {
            return stream.map(path -> path.getFileName().toString()).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path createUploadDirectory() {
        try {
            return Files.createTempDirectory("yasong-contest-file-test-");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
