package com.bang9634.yasongmuseum.common.security;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import com.bang9634.yasongmuseum.user.dto.UpdateUserRequest;
import com.bang9634.yasongmuseum.user.entity.User;
import com.bang9634.yasongmuseum.user.entity.UserRole;
import com.bang9634.yasongmuseum.user.repository.UserRepository;
import com.bang9634.yasongmuseum.user.service.UserService;

import tools.jackson.databind.json.JsonMapper;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;

/** Issued access tokens follow the current state of the account they were issued for. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "AUTH_INTEGRATION_TESTS", matches = "true")
class AccessTokenLifecycleIntegrationTest {
    private static final String PREFIX = "token-test-";
    private static final String PASSWORD = "disposable-password-1";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @DynamicPropertySource
    static void requireDisposableDatabase(DynamicPropertyRegistry properties) {
        String url = System.getenv("DB_URL");
        if (url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/(yasongmuseum_ci|yasong_auth_test_[a-zA-Z0-9_]+)(\\?.*)?")) {
            throw new IllegalStateException("Auth integration tests require a loopback disposable test database.");
        }
        properties.add("server.address", () -> "127.0.0.1");
    }

    @Value("${local.server.port}")
    int port;

    @Value("${jwt.secret}")
    String secret;

    @Autowired UserRepository users;
    @Autowired UserService userService;
    @Autowired PasswordEncoder encoder;
    @Autowired JwtTokenProvider tokens;
    @Autowired DataSource dataSource;
    @Autowired TransactionTemplate transactions;

    private final HttpClient http = HttpClient.newHttpClient();
    private final List<Long> createdUserIds = new ArrayList<>();

    @AfterEach
    void removeFixtures() {
        var jdbc = new JdbcTemplate(dataSource);
        for (Long id : createdUserIds) {
            jdbc.update("DELETE FROM login_logs WHERE user_id = ?", id);
            jdbc.update("DELETE FROM users WHERE id = ?", id);
        }
        createdUserIds.clear();
    }

    @Test
    void aFreshTokenAuthenticatesWithTheStoredRole() throws Exception {
        User admin = createUser(UserRole.ADMIN);
        String token = login(admin.getUsername(), PASSWORD);

        assertEquals(200, get("/api/users/me", token));
        assertEquals(200, get("/api/admin/users", token));
    }

    @Test
    void aDemotedAdministratorsEarlierTokenNoLongerAuthenticates() throws Exception {
        createUser(UserRole.ADMIN); // another administrator remains after the demotion
        User admin = createUser(UserRole.ADMIN);
        String earlier = login(admin.getUsername(), PASSWORD);
        assertEquals(200, get("/api/admin/users", earlier));

        userService.updateUserRole(admin.getId(), UserRole.USER);

        assertEquals(401, get("/api/admin/users", earlier));
        assertEquals(401, get("/api/users/me", earlier));

        String current = login(admin.getUsername(), PASSWORD);
        assertEquals(200, get("/api/users/me", current));
        assertEquals(403, get("/api/admin/users", current));
    }

    @Test
    void anEarlierTokenStopsWorkingAfterAPasswordChange() throws Exception {
        User user = createUser(UserRole.USER);
        String earlier = login(user.getUsername(), PASSWORD);

        String body = JSON.writeValueAsString(Map.of(
            "currentPassword", PASSWORD, "newPassword", "disposable-password-2"));
        var change = HttpRequest.newBuilder(uri("/api/users/me/password"))
            .header("Authorization", "Bearer " + earlier)
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(body)).build();
        int status = http.send(change, HttpResponse.BodyHandlers.discarding()).statusCode();
        assertTrue(status >= 200 && status < 300, "password change status " + status);

        assertEquals(401, get("/api/users/me", earlier));
        assertEquals(200, get("/api/users/me", login(user.getUsername(), "disposable-password-2")));
    }

    @Test
    void aDeletedAccountsTokenIsRejectedEvenIfTheUsernameIsReused() throws Exception {
        createUser(UserRole.ADMIN); // another administrator remains after the deletion
        User user = createUser(UserRole.ADMIN);
        String earlier = login(user.getUsername(), PASSWORD);

        userService.deleteUserById(user.getId());
        assertEquals(401, get("/api/users/me", earlier));

        createUser(UserRole.ADMIN, user.getUsername());
        assertEquals(401, get("/api/users/me", earlier));
        assertEquals(401, get("/api/admin/users", earlier));
    }

    @Test
    void reassigningTheSameRoleKeepsIssuedTokensValid() throws Exception {
        createUser(UserRole.ADMIN);
        User manager = createUser(UserRole.MANAGER);
        String token = login(manager.getUsername(), PASSWORD);

        userService.updateUserRole(manager.getId(), UserRole.MANAGER);

        assertEquals(manager.getTokenVersion(), users.findById(manager.getId()).orElseThrow().getTokenVersion());
        assertEquals(200, get("/api/users/me", token));
    }

    @Test
    void aConcurrentProfileEditDoesNotRestoreAnEarlierRole() throws Exception {
        createUser(UserRole.ADMIN);
        User admin = createUser(UserRole.ADMIN);
        var profileLoaded = new CountDownLatch(1);
        var roleChanged = new CountDownLatch(1);
        var request = new UpdateUserRequest();
        request.setName("Edited name");
        request.setEmail(admin.getEmail());

        try (var executor = Executors.newSingleThreadExecutor()) {
            var profileEdit = executor.submit(() -> transactions.executeWithoutResult(status -> {
                users.findById(admin.getId()).orElseThrow(); // read before the role change commits
                profileLoaded.countDown();
                try {
                    assertTrue(roleChanged.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException error) {
                    throw new IllegalStateException(error);
                }
                userService.updateUserByUsername(admin.getUsername(), request);
            }));
            assertTrue(profileLoaded.await(10, TimeUnit.SECONDS));
            userService.updateUserRole(admin.getId(), UserRole.USER);
            roleChanged.countDown();
            profileEdit.get(10, TimeUnit.SECONDS);
        }

        User stored = users.findById(admin.getId()).orElseThrow();
        assertEquals(UserRole.USER, stored.getRole());
        assertEquals("Edited name", stored.getName());
        assertEquals(admin.getTokenVersion() + 1, stored.getTokenVersion());
    }

    @Test
    void aTokenWithoutAVersionClaimIsRejected() throws Exception {
        User admin = createUser(UserRole.ADMIN);
        String legacy = Jwts.builder()
            .subject(admin.getUsername())
            .claim("userId", admin.getId())
            .claim("role", UserRole.ADMIN.name())
            .issuedAt(new Date())
            .expiration(new Date(System.currentTimeMillis() + 60_000))
            .signWith(Keys.hmacShaKeyFor(Decoders.BASE64.decode(secret)), Jwts.SIG.HS256)
            .compact();

        assertEquals(401, get("/api/users/me", legacy));
        assertEquals(401, get("/api/admin/users", legacy));
    }

    @Test
    void theRoleClaimInsideATokenDoesNotGrantAuthorities() throws Exception {
        User user = createUser(UserRole.USER);
        String token = tokens.createToken(user.getUsername(), user.getId(), UserRole.ADMIN, user.getTokenVersion());

        assertEquals(200, get("/api/users/me", token));
        assertEquals(403, get("/api/admin/users", token));
    }

    @Test
    void missingAndMalformedTokensAreTreatedAsUnauthenticated() throws Exception {
        assertEquals(401, get("/api/users/me", null));
        assertEquals(401, get("/api/users/me", "not-a-token"));
        assertEquals(200, get("/api/notices", "not-a-token"));
    }

    private User createUser(UserRole role) {
        return createUser(role, PREFIX + UUID.randomUUID().toString().substring(0, 12));
    }

    private User createUser(UserRole role, String username) {
        var user = new User();
        user.setUsername(username);
        user.setEmail(UUID.randomUUID().toString().substring(0, 12) + "@example.test");
        user.setName("Token test");
        user.setPassword(encoder.encode(PASSWORD));
        user.setRole(role);
        User saved = users.saveAndFlush(user);
        createdUserIds.add(saved.getId());
        return saved;
    }

    private String login(String username, String password) throws Exception {
        String body = JSON.writeValueAsString(Map.of("username", username, "password", password));
        var request = HttpRequest.newBuilder(uri("/api/auth/login"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return JSON.readTree(response.body()).get("token").asText();
    }

    private int get(String path, String token) throws Exception {
        var builder = HttpRequest.newBuilder(uri(path)).GET();
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return http.send(builder.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }
}
