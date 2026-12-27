package com.bang9634.yasongmuseum.common.service;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import com.bang9634.yasongmuseum.common.dto.OrphanFileReport;
import com.bang9634.yasongmuseum.common.exception.BusinessException;

/** Verifies the dry-run orphan report against real MySQL references. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"spring.profiles.active=prod", "file.cleanup.scheduler-enabled=false"})
@EnabledIfEnvironmentVariable(named = "FILE_INTEGRATION_TESTS", matches = "true")
class OrphanFileReportIntegrationTest {
    private static final Path UPLOADS = createUploadDirectory();
    private static final Instant OLD = Instant.now().minus(Duration.ofDays(30));

    @Autowired OrphanFileReportService reports;
    @Autowired PendingFileDeletions pending;
    @Autowired TransactionTemplate transactions;
    @Autowired JdbcTemplate jdbc;
    @Value("${local.server.port}") int port;

    @DynamicPropertySource
    static void requireDisposableDatabase(DynamicPropertyRegistry properties) {
        String url = System.getenv("DB_URL");
        if (url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/(yasongmuseum_ci|yasong_file_test_[a-zA-Z0-9_]+)(\\?.*)?")) {
            throw new IllegalStateException("File integration tests require a loopback disposable test database.");
        }
        properties.add("file.upload.dir", UPLOADS::toString);
        properties.add("server.address", () -> "127.0.0.1");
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
        jdbc.update("DELETE FROM update_logs WHERE title LIKE 'file-test-%'");
        jdbc.update("DELETE FROM pending_file_deletions WHERE file_url LIKE '%orphan-test-%'");
        jdbc.update("DELETE FROM notice_attachments WHERE file_url LIKE '%orphan-test-%'");
    }

    @Test
    void reportsOnlyOldUnreferencedFilesAndDeletesNothing() {
        String orphan = seedFile("photos", OLD);
        String nestedOrphan = seedFile("notice_content/2024", OLD);
        String recent = seedFile("photos", Instant.now());
        String stored = seedFile("exhibitions", OLD);
        String embedded = seedFile("notice_content", OLD);
        String queued = seedFile("photos", OLD);
        jdbc.update("""
            INSERT INTO exhibitions (title, location, image_url, description, exhibition_type, start_date, end_date, created_at, updated_at)
            VALUES ('file-test-stored', '장소', ?, '설명', 'GENERAL', NOW(), NOW(), NOW(), NOW())
            """, stored);
        jdbc.update("""
            INSERT INTO update_logs (title, version, update_date, content, created_at, updated_at)
            VALUES ('file-test-embedded', 'test', CURDATE(), ?, NOW(), NOW())
            """, "<img src=\"https://example.org" + embedded + "\">");
        transactions.executeWithoutResult(status -> pending.schedule(queued));

        OrphanFileReport report = reports.report(7);

        assertEquals(List.of(orphan, nestedOrphan).stream().sorted().toList(),
            report.files().stream().map(OrphanFileReport.OrphanFile::url).toList());
        assertEquals(6, report.scannedFiles());
        assertEquals(1, report.recentFiles());
        assertEquals(2, report.referencedFiles());
        assertEquals(1, report.queuedFiles());
        assertEquals(2, report.orphanFiles());
        assertFalse(report.truncated());
        for (String url : List.of(orphan, nestedOrphan, recent, stored, embedded, queued)) {
            assertTrue(Files.exists(path(url)), "Dry run must not delete " + url);
        }
    }

    @Test
    void privateAttachmentFilesAreJudgedByTheirStoredReferences() {
        String recorded = seedFile(AttachmentStorage.NOTICE_DIRECTORY, OLD);
        String unrecorded = seedFile(AttachmentStorage.CONTEST_DIRECTORY, OLD);
        jdbc.update("INSERT INTO notice_attachments (notice_id, file_name, file_url, file_size, content_type) "
            + "VALUES (NULL, 'orphan-test.pdf', ?, 3, 'application/pdf')", recorded);

        OrphanFileReport report = reports.report(7);

        assertEquals(List.of(unrecorded), report.files().stream().map(OrphanFileReport.OrphanFile::url).toList());
        assertEquals(2, report.scannedFiles());
        assertEquals(1, report.referencedFiles());
    }

    @Test
    void gracePeriodOutsideTheAllowedRangeIsRejected() {
        assertThrows(BusinessException.class, () -> reports.report(0));
        assertThrows(BusinessException.class, () -> reports.report(OrphanFileReportService.MAX_GRACE_DAYS + 1));
    }

    @Test
    void theEndpointRequiresAnAuthenticatedAdministrator() throws Exception {
        var response = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/admin/files/orphans")).GET().build(),
            HttpResponse.BodyHandlers.discarding());

        assertTrue(response.statusCode() == 401 || response.statusCode() == 403,
            "Unexpected status " + response.statusCode());
    }

    private static String seedFile(String subDir, Instant modified) {
        String name = "orphan-test-" + UUID.randomUUID() + ".webp";
        Path file = UPLOADS.resolve(subDir).resolve(name);
        try {
            Files.createDirectories(file.getParent());
            Files.write(file, new byte[] {1, 2, 3});
            Files.setLastModifiedTime(file, FileTime.from(modified));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return "/uploads/" + subDir + "/" + name;
    }

    private static Path path(String url) {
        return UPLOADS.resolve(url.substring("/uploads/".length()));
    }

    private static Path createUploadDirectory() {
        try {
            return Files.createTempDirectory("yasong-orphan-test-");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
