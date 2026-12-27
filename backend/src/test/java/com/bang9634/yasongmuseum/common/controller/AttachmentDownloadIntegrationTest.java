package com.bang9634.yasongmuseum.common.controller;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.bang9634.yasongmuseum.common.service.AttachmentStorage;
import com.bang9634.yasongmuseum.user.entity.UserRole;

/**
 * Verifies over HTTP, through the real security filter chain and MySQL, that attachments
 * are served only when their parent content is readable by the requester.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"spring.profiles.active=prod", "file.cleanup.scheduler-enabled=false"})
@EnabledIfEnvironmentVariable(named = "FILE_INTEGRATION_TESTS", matches = "true")
class AttachmentDownloadIntegrationTest {
    private static final Path UPLOADS = createUploadDirectory();
    private static final String PREFIX = "download-test-";
    private static final byte[] CONTENT = "attachment body".getBytes(StandardCharsets.UTF_8);
    /** Disposable credential used only for accounts this test creates and removes. */
    private static final String TEST_PASSWORD = "download-test-only-password";
    private static final Pattern TOKEN = Pattern.compile("\"token\"\\s*:\\s*\"([^\"]+)\"");

    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder passwordEncoder;

    private Long authorId;
    private String fileUrl;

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
    void seedAuthorAndFile() throws IOException {
        authorId = createUser(UserRole.MANAGER);
        Files.createDirectories(UPLOADS.resolve("notices"));
        String stored = PREFIX + UUID.randomUUID() + ".pdf";
        Files.write(UPLOADS.resolve("notices").resolve(stored), CONTENT);
        fileUrl = "/uploads/notices/" + stored;
    }

    @AfterEach
    void cleanFixtures() {
        jdbc.update("DELETE a FROM notice_attachments a JOIN notices n ON a.notice_id = n.id WHERE n.title LIKE ?", PREFIX + "%");
        jdbc.update("DELETE FROM notices WHERE title LIKE ?", PREFIX + "%");
        jdbc.update("DELETE FROM contests WHERE title LIKE ?", PREFIX + "%");
        jdbc.update("DELETE FROM login_logs WHERE username LIKE ?", PREFIX + "%");
        jdbc.update("DELETE FROM users WHERE username LIKE ?", PREFIX + "%");
    }

    @AfterAll
    static void removeUploads() throws IOException {
        try (var paths = Files.walk(UPLOADS)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    @Test
    void publishedNoticeAttachmentIsServedWithOriginalFilename() throws Exception {
        long attachmentId = noticeAttachment("PUBLISHED", false);

        var response = get("/api/files/attachments/" + attachmentId, null);

        assertEquals(200, response.statusCode());
        assertArrayEquals(CONTENT, response.body());
        assertEquals("application/pdf", response.headers().firstValue("Content-Type").orElse(""));
        assertEquals(String.valueOf(CONTENT.length), response.headers().firstValue("Content-Length").orElse(""));
        String disposition = response.headers().firstValue("Content-Disposition").orElse("");
        assertTrue(disposition.startsWith("attachment;"), disposition);
        assertTrue(disposition.contains("filename*=UTF-8''%EC%95%88%EB%82%B4.pdf"), disposition);
    }

    @Test
    void responseTypeFollowsTheStoredFileExtensionNotTheRecordedType() throws Exception {
        for (String recorded : new String[] {null, "not a type", "text/html"}) {
            var response = get("/api/files/attachments/" + noticeAttachment("PUBLISHED", false, fileUrl, recorded), null);
            assertEquals(200, response.statusCode(), String.valueOf(recorded));
            assertArrayEquals(CONTENT, response.body());
            assertEquals("application/pdf", response.headers().firstValue("Content-Type").orElse(""), String.valueOf(recorded));
        }
    }

    @Test
    void responseLengthFollowsTheStoredFileNotTheRecordedSize() throws Exception {
        for (Long recorded : new Long[] {null, 1L}) {
            var response = get("/api/files/attachments/"
                + noticeAttachment("PUBLISHED", false, fileUrl, "application/pdf", recorded), null);
            assertEquals(200, response.statusCode(), String.valueOf(recorded));
            assertArrayEquals(CONTENT, response.body());
            assertEquals(String.valueOf(CONTENT.length),
                response.headers().firstValue("Content-Length").orElse(""), String.valueOf(recorded));
        }
    }

    @Test
    void unknownExtensionIsServedAsOctetStream() throws Exception {
        String stored = PREFIX + UUID.randomUUID() + ".hwp";
        Files.write(UPLOADS.resolve("notices").resolve(stored), CONTENT);

        var response = get("/api/files/attachments/"
            + noticeAttachment("PUBLISHED", false, "/uploads/notices/" + stored, "application/pdf"), null);

        assertEquals(200, response.statusCode());
        assertArrayEquals(CONTENT, response.body());
        assertEquals("application/octet-stream", response.headers().firstValue("Content-Type").orElse(""));
        assertTrue(response.headers().firstValue("Content-Disposition").orElse("").startsWith("attachment;"));
    }

    @Test
    void hiddenNoticeAttachmentRespondsLikeAMissingAttachment() throws Exception {
        assertNotFoundLikeMissing("/api/files/attachments/" + noticeAttachment("HIDDEN", false), null);
    }

    @Test
    void draftNoticeAttachmentRespondsLikeAMissingAttachment() throws Exception {
        assertNotFoundLikeMissing("/api/files/attachments/" + noticeAttachment("DRAFT", false), null);
    }

    @Test
    void deletedNoticeAttachmentRespondsLikeAMissingAttachment() throws Exception {
        assertNotFoundLikeMissing("/api/files/attachments/" + noticeAttachment("PUBLISHED", true), null);
    }

    @Test
    void ordinaryUserCannotReadHiddenNoticeAttachment() throws Exception {
        long attachmentId = noticeAttachment("HIDDEN", false);
        assertNotFoundLikeMissing("/api/files/attachments/" + attachmentId, token(UserRole.USER));
    }

    @Test
    void contentManagersCanReadHiddenAndDraftNoticeAttachments() throws Exception {
        for (UserRole role : new UserRole[] {UserRole.MANAGER, UserRole.ADMIN}) {
            for (String status : new String[] {"HIDDEN", "DRAFT"}) {
                var response = get("/api/files/attachments/" + noticeAttachment(status, false), token(role));
                assertEquals(200, response.statusCode(), role + " " + status);
                assertArrayEquals(CONTENT, response.body());
            }
        }
    }

    @Test
    void contentManagersCannotReadDeletedNoticeAttachments() throws Exception {
        long attachmentId = noticeAttachment("PUBLISHED", true);
        assertNotFoundLikeMissing("/api/files/attachments/" + attachmentId, token(UserRole.ADMIN));
    }

    @Test
    void existingContestAttachmentIsServed() throws Exception {
        long contestId = contest();
        long attachmentId = contestAttachment(contestId);

        var response = get("/api/files/contest-attachments/" + attachmentId, null);

        assertEquals(200, response.statusCode());
        assertArrayEquals(CONTENT, response.body());
        assertEquals("application/pdf", response.headers().firstValue("Content-Type").orElse(""));
        assertTrue(response.headers().firstValue("Content-Disposition").orElse("").startsWith("attachment;"));
    }

    /**
     * Contest attachments are removed by the foreign key's ON DELETE CASCADE, so this case
     * also passes without the controller's parent check. The missing-parent branch itself is
     * covered by FileDownloadControllerTest#contestAttachmentIsNotServedWhenTheContestIsGone.
     */
    @Test
    void deletedContestAttachmentRespondsLikeAMissingAttachment() throws Exception {
        long contestId = contest();
        long attachmentId = contestAttachment(contestId);
        jdbc.update("DELETE FROM contests WHERE id = ?", contestId);

        var response = get("/api/files/contest-attachments/" + attachmentId, null);
        var missing = get("/api/files/contest-attachments/" + Long.MAX_VALUE, null);

        assertEquals(404, response.statusCode());
        assertEquals(message(missing), message(response));
    }

    @Test
    void recordedAttachmentIsNotServedFromThePublicUploadPath() throws Exception {
        // The seeded name carries no attachment prefix, like attachments stored under an older naming scheme.
        long attachmentId = noticeAttachment("PUBLISHED", false);

        assertEquals(404, get(fileUrl, null).statusCode());
        assertEquals(404, get(fileUrl, token(UserRole.ADMIN)).statusCode());
        assertEquals(200, get("/api/files/attachments/" + attachmentId, null).statusCode());
    }

    @Test
    void hiddenNoticeAttachmentIsNotServedFromThePublicUploadPath() throws Exception {
        long attachmentId = noticeAttachment("HIDDEN", false);

        assertEquals(404, get(fileUrl, null).statusCode());
        assertNotFoundLikeMissing("/api/files/attachments/" + attachmentId, null);
    }

    @Test
    void contestAttachmentIsNotServedFromThePublicUploadPath() throws Exception {
        String url = seed("contests", PREFIX + UUID.randomUUID() + ".pdf");
        long attachmentId = contestAttachment(contest(), url);

        assertEquals(404, get(url, null).statusCode());
        assertEquals(200, get("/api/files/contest-attachments/" + attachmentId, null).statusCode());
    }

    @Test
    void attachmentNamedFilesAreNotServedEvenWithoutARecord() throws Exception {
        for (String url : new String[] {
                seed("notices", AttachmentStorage.NOTICE_PREFIX + UUID.randomUUID() + ".pdf"),
                seed("contests", AttachmentStorage.CONTEST_PREFIX + UUID.randomUUID() + ".png"),
                seed("notices", "NOTICE-ATTACHMENT-" + UUID.randomUUID() + ".pdf")}) {
            assertEquals(404, get(url, null).statusCode(), url);
        }
    }

    @Test
    void filesInThePrivateDirectoryAreNeverServed() throws Exception {
        String url = seed(AttachmentStorage.NOTICE_DIRECTORY, PREFIX + UUID.randomUUID() + ".png");
        String relative = url.substring("/uploads/".length());

        assertEquals(404, get(url, null).statusCode());
        // Spellings of the same path are rejected (400) by the request firewall or answered 404.
        for (String spelling : new String[] {
                "/uploads/./" + relative,
                "/uploads/notices/../" + relative,
                "/uploads/%70rivate/" + relative.substring("private/".length()),
                "/uploads/PRIVATE/" + relative.substring("private/".length())}) {
            var response = get(spelling, null);
            assertTrue(response.statusCode() == 400 || response.statusCode() == 404,
                spelling + " -> " + response.statusCode());
            assertFalse(java.util.Arrays.equals(CONTENT, response.body()), spelling);
        }
    }

    @Test
    void aLinkInThePublicDirectoryDoesNotExposeAPrivateFile() throws Exception {
        String target = seed(AttachmentStorage.NOTICE_DIRECTORY, PREFIX + UUID.randomUUID() + ".png");
        Path link = UPLOADS.resolve("notice_content").resolve(PREFIX + UUID.randomUUID() + ".png");
        Files.createDirectories(link.getParent());
        Files.createSymbolicLink(link, UPLOADS.resolve(target.substring("/uploads/".length())));

        assertEquals(404, get("/uploads/notice_content/" + link.getFileName(), null).statusCode());
    }

    @Test
    void contentAndContestImagesAreStillServedFromThePublicUploadPath() throws Exception {
        for (String url : new String[] {
                seed("notice_content", "notice-content-" + UUID.randomUUID() + ".png"),
                seed("contests", "contest-" + UUID.randomUUID() + ".png"),
                seed("exhibitions", "exhibition-" + UUID.randomUUID() + ".png"),
                seed("collections", "collection-" + UUID.randomUUID() + ".png")}) {
            var response = get(url, null);
            assertEquals(200, response.statusCode(), url);
            assertArrayEquals(CONTENT, response.body());
            assertTrue(response.headers().firstValue("Cache-Control").orElse("").contains("max-age"), url);
        }
    }

    @Test
    void missingUploadRespondsNotFound() throws Exception {
        assertEquals(404, get("/uploads/notice_content/" + PREFIX + UUID.randomUUID() + ".png", null).statusCode());
    }

    @Test
    void attachmentsInThePrivateDirectoryAreServedByTheDownloadApi() throws Exception {
        String noticeUrl = seed(AttachmentStorage.NOTICE_DIRECTORY, AttachmentStorage.NOTICE_PREFIX + UUID.randomUUID() + ".pdf");
        String contestUrl = seed(AttachmentStorage.CONTEST_DIRECTORY, AttachmentStorage.CONTEST_PREFIX + UUID.randomUUID() + ".pdf");

        for (String path : new String[] {
                "/api/files/attachments/" + noticeAttachment("PUBLISHED", false, noticeUrl, "application/pdf"),
                "/api/files/contest-attachments/" + contestAttachment(contest(), contestUrl)}) {
            var response = get(path, null);
            assertEquals(200, response.statusCode(), path);
            assertArrayEquals(CONTENT, response.body());
            assertTrue(response.headers().firstValue("Content-Disposition").orElse("").startsWith("attachment;"));
        }
        assertEquals(404, get(noticeUrl, null).statusCode());
        assertEquals(404, get(contestUrl, null).statusCode());
    }

    private static String seed(String directory, String name) throws IOException {
        Files.createDirectories(UPLOADS.resolve(directory));
        Files.write(UPLOADS.resolve(directory).resolve(name), CONTENT);
        return "/uploads/" + directory + "/" + name;
    }

    private void assertNotFoundLikeMissing(String path, String token) throws Exception {
        var response = get(path, token);
        var missing = get("/api/files/attachments/" + Long.MAX_VALUE, token);
        assertEquals(404, missing.statusCode());
        assertEquals(404, response.statusCode());
        assertEquals(message(missing), message(response));
        assertTrue(message(response).contains("\"message\":\"" + FileDownloadController.ATTACHMENT_NOT_FOUND + "\""),
            message(response));
    }

    private static String message(HttpResponse<byte[]> response) {
        // The error body also carries the request path; compare only the message field.
        String body = new String(response.body(), StandardCharsets.UTF_8);
        int start = body.indexOf("\"message\"");
        int end = body.indexOf(',', start);
        return start < 0 ? body : body.substring(start, end < 0 ? body.length() : end);
    }

    private HttpResponse<byte[]> get(String path, String token) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET();
        if (token != null) request.header("Authorization", "Bearer " + token);
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    /** Creates a fresh account with the role and signs in once through the public login API. */
    private String token(UserRole role) throws Exception {
        String username = usernameOf(createUser(role));
        String body = "{\"username\":\"" + username + "\",\"password\":\"" + TEST_PASSWORD + "\"}";
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/auth/login"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        Matcher matcher = TOKEN.matcher(response.body());
        assertTrue(matcher.find(), "login response must contain a token");
        return matcher.group(1);
    }

    private long createUser(UserRole role) {
        String name = PREFIX + UUID.randomUUID().toString().substring(0, 8);
        return insert("INSERT INTO users (email, username, password, name, role, created_at, updated_at) "
                + "VALUES (?, ?, ?, 'tester', ?, NOW(), NOW())",
            name + "@example.invalid", name, passwordEncoder.encode(TEST_PASSWORD), role.name());
    }

    private String usernameOf(long userId) {
        return jdbc.queryForObject("SELECT username FROM users WHERE id = ?", String.class, userId);
    }

    private long noticeAttachment(String status, boolean deleted) {
        return noticeAttachment(status, deleted, fileUrl, "application/pdf");
    }

    private long noticeAttachment(String status, boolean deleted, String storedUrl, String storedContentType) {
        return noticeAttachment(status, deleted, storedUrl, storedContentType, (long) CONTENT.length);
    }

    private long noticeAttachment(String status, boolean deleted, String storedUrl, String storedContentType,
                                  Long storedSize) {
        long noticeId = insert("INSERT INTO notices (title, content, category, is_pinned, view_count, status, author_id, "
                + "created_at, updated_at, deleted_at) VALUES (?, 'body', 'GENERAL', FALSE, 0, ?, ?, NOW(), NOW(), "
                + (deleted ? "NOW()" : "NULL") + ")",
            PREFIX + UUID.randomUUID(), status, authorId);
        return insert("INSERT INTO notice_attachments (notice_id, file_name, file_url, file_size, content_type, uploaded_at) "
                + "VALUES (?, '안내.pdf', ?, ?, ?, NOW())",
            noticeId, storedUrl, storedSize, storedContentType);
    }

    private long contest() {
        LocalDateTime start = LocalDateTime.of(2030, 1, 1, 0, 0);
        return insert("INSERT INTO contests (title, location, image_url, host, description, announcement_url, "
                + "start_date, end_date, created_at, updated_at) VALUES (?, '장소', '/uploads/contests/none.png', '주최', "
                + "'설명', 'https://example.com/notice', ?, ?, NOW(), NOW())",
            PREFIX + UUID.randomUUID(), start, start.plusDays(10));
    }

    private long contestAttachment(long contestId) {
        return contestAttachment(contestId, fileUrl);
    }

    private long contestAttachment(long contestId, String storedUrl) {
        return insert("INSERT INTO contest_attachments (contest_id, file_name, file_url, file_size, content_type, uploaded_at) "
                + "VALUES (?, '안내.pdf', ?, ?, 'application/pdf', NOW())",
            contestId, storedUrl, (long) CONTENT.length);
    }

    private long insert(String sql, Object... args) {
        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < args.length; i++) statement.setObject(i + 1, args[i]);
            return statement;
        }, keys);
        return keys.getKey().longValue();
    }

    private static Path createUploadDirectory() {
        try {
            return Files.createTempDirectory("yasong-download-test-");
        } catch (IOException error) {
            throw new ExceptionInInitializerError(error);
        }
    }
}
