package com.bang9634.yasongmuseum.notice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies over HTTP and MySQL that previous/next notice navigation follows the public
 * list order and visibility rules.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"spring.profiles.active=prod", "file.cleanup.scheduler-enabled=false"})
@EnabledIfEnvironmentVariable(named = "FILE_INTEGRATION_TESTS", matches = "true")
class NoticeNavigationIntegrationTest {
    private static final String PREFIX = "navigation-test-";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate jdbc;

    private final HttpClient client = HttpClient.newHttpClient();
    private long authorId;

    // Expected public list order, top to bottom.
    private long pinnedNewest;
    private long pinnedOlder;
    private long unpinnedNewest;
    private long tieInsertedLater;
    private long tieInsertedFirst;
    private long unpinnedOldest;

    // Not publicly visible.
    private long hiddenPinned;
    private long draftUnpinned;
    private long deletedUnpinned;

    @DynamicPropertySource
    static void requireDisposableDatabase(DynamicPropertyRegistry properties) {
        String url = System.getenv("DB_URL");
        if (url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/(yasongmuseum_ci|yasong_file_test_[a-zA-Z0-9_]+)(\\?.*)?")) {
            throw new IllegalStateException("Notice navigation tests require a loopback disposable test database.");
        }
        properties.add("server.address", () -> "127.0.0.1");
    }

    @BeforeEach
    void seedNotices() {
        String name = PREFIX + UUID.randomUUID().toString().substring(0, 8);
        authorId = insert("INSERT INTO users (email, username, password, name, role, created_at, updated_at) "
                + "VALUES (?, ?, 'unused', 'tester', 'MANAGER', NOW(), NOW())",
            name + "@example.invalid", name);

        // Far-future and far-past timestamps keep the fixtures at the edges of the list.
        pinnedNewest = notice(true, "PUBLISHED", at(2099, 1, 2), false);
        hiddenPinned = notice(true, "HIDDEN", at(2099, 1, 1, 12), false);
        pinnedOlder = notice(true, "PUBLISHED", at(2099, 1, 1), false);
        // Newer than every pinned notice, still listed after them.
        unpinnedNewest = notice(false, "PUBLISHED", at(2099, 6, 1), false);
        draftUnpinned = notice(false, "DRAFT", at(2099, 5, 1), false);
        tieInsertedFirst = notice(false, "PUBLISHED", at(2099, 3, 1), false);
        tieInsertedLater = notice(false, "PUBLISHED", at(2099, 3, 1), false);
        deletedUnpinned = notice(false, "PUBLISHED", at(2099, 2, 1), true);
        unpinnedOldest = notice(false, "PUBLISHED", at(1970, 1, 2), false);
    }

    @AfterEach
    void cleanFixtures() {
        jdbc.update("DELETE FROM notices WHERE title LIKE ?", PREFIX + "%");
        jdbc.update("DELETE FROM users WHERE username LIKE ?", PREFIX + "%");
    }

    @Test
    void publicListUsesPinnedThenNewestThenHigherIdOrder() throws Exception {
        assertEquals(expectedOrder(), listedFixtureIds());
    }

    @Test
    void navigationLinksNeighboursInPublicListOrder() throws Exception {
        List<Long> order = expectedOrder();
        for (int i = 0; i < order.size(); i++) {
            JsonNode body = navigation(order.get(i));
            Long expectedNext = i == 0 ? null : order.get(i - 1);
            Long expectedPrevious = i == order.size() - 1 ? null : order.get(i + 1);
            assertEquals(expectedNext, idOf(body.get("next")), "next of " + order.get(i));
            assertEquals(expectedPrevious, idOf(body.get("previous")), "previous of " + order.get(i));
        }
    }

    @Test
    void firstAndLastNoticesHaveOnlyOneNeighbour() throws Exception {
        JsonNode first = navigation(pinnedNewest);
        assertTrue(first.get("next").isNull());
        assertEquals(pinnedOlder, idOf(first.get("previous")));
        assertEquals(title(pinnedOlder), first.get("previous").get("title").asString());

        JsonNode last = navigation(unpinnedOldest);
        assertTrue(last.get("previous").isNull());
        assertEquals(tieInsertedFirst, idOf(last.get("next")));
    }

    @Test
    void hiddenDraftDeletedAndMissingNoticesAreNotFoundLikeTheDetailEndpoint() throws Exception {
        for (long id : new long[] {hiddenPinned, draftUnpinned, deletedUnpinned, Long.MAX_VALUE}) {
            HttpResponse<String> navigation = get("/api/notices/" + id + "/navigation");
            HttpResponse<String> detail = get("/api/notices/" + id);
            assertEquals(404, detail.statusCode(), detail.body());
            assertEquals(404, navigation.statusCode(), navigation.body());
            assertEquals(JSON.readTree(detail.body()).get("message"), JSON.readTree(navigation.body()).get("message"));
        }
    }

    @Test
    void navigationDoesNotChangeTheViewCount() throws Exception {
        navigation(pinnedOlder);
        assertEquals(0, jdbc.queryForObject("SELECT view_count FROM notices WHERE id = ?", Integer.class, pinnedOlder));
    }

    private List<Long> expectedOrder() {
        return List.of(pinnedNewest, pinnedOlder, unpinnedNewest, tieInsertedLater, tieInsertedFirst, unpinnedOldest);
    }

    private List<Long> listedFixtureIds() throws Exception {
        Set<Long> fixtures = new HashSet<>(List.of(pinnedNewest, pinnedOlder, unpinnedNewest, tieInsertedLater,
            tieInsertedFirst, unpinnedOldest, hiddenPinned, draftUnpinned, deletedUnpinned));
        List<Long> listed = new ArrayList<>();
        for (int page = 1; ; page++) {
            HttpResponse<String> response = get("/api/notices?page=" + page + "&limit=100");
            assertEquals(200, response.statusCode(), response.body());
            JsonNode body = JSON.readTree(response.body());
            for (JsonNode item : body.get("content")) {
                long id = item.get("id").asLong();
                if (fixtures.contains(id)) listed.add(id);
            }
            if (page >= body.get("totalPages").asInt()) return listed;
        }
    }

    private JsonNode navigation(long id) throws Exception {
        HttpResponse<String> response = get("/api/notices/" + id + "/navigation");
        assertEquals(200, response.statusCode(), response.body());
        return JSON.readTree(response.body());
    }

    private static Long idOf(JsonNode item) {
        return item == null || item.isNull() ? null : item.get("id").asLong();
    }

    private String title(long id) {
        return jdbc.queryForObject("SELECT title FROM notices WHERE id = ?", String.class, id);
    }

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private long notice(boolean pinned, String status, LocalDateTime createdAt, boolean deleted) {
        return insert("INSERT INTO notices (title, content, category, is_pinned, view_count, status, author_id, "
                + "created_at, updated_at, deleted_at) VALUES (?, 'body', 'GENERAL', ?, 0, ?, ?, ?, ?, "
                + (deleted ? "NOW()" : "NULL") + ")",
            PREFIX + UUID.randomUUID(), pinned, status, authorId, createdAt, createdAt);
    }

    private static LocalDateTime at(int year, int month, int day) {
        return at(year, month, day, 0);
    }

    private static LocalDateTime at(int year, int month, int day, int hour) {
        return LocalDateTime.of(year, month, day, hour, 0);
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
}
