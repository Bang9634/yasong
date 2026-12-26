package com.bang9634.yasongmuseum.user.service;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import com.bang9634.yasongmuseum.user.dto.DeleteUserRequest;
import com.bang9634.yasongmuseum.user.dto.UpdateUserRequest;
import com.bang9634.yasongmuseum.user.entity.User;
import com.bang9634.yasongmuseum.user.entity.UserRole;
import com.bang9634.yasongmuseum.user.exception.LastAdministratorException;
import com.bang9634.yasongmuseum.user.exception.UserNotFoundException;
import com.bang9634.yasongmuseum.user.repository.UserRepository;

/** Verifies that at least one administrator is kept, including under concurrent requests, on real MySQL. */
@SpringBootTest(properties = "spring.profiles.active=prod")
@EnabledIfEnvironmentVariable(named = "BOOTSTRAP_INTEGRATION_TESTS", matches = "true")
class AdministratorGuardIntegrationTest {
    private static final String PREFIX = "admin-guard-test-";

    @Autowired UserService service;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder encoder;
    @Autowired TransactionTemplate transactions;
    @Autowired JdbcTemplate jdbc;

    @DynamicPropertySource
    static void requireDisposableDatabase(DynamicPropertyRegistry properties) {
        String url = System.getenv("DB_URL");
        if (url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/(yasongmuseum_ci|yasong_bootstrap_test_[a-zA-Z0-9_]+)(\\?.*)?")) {
            throw new IllegalStateException("Administrator guard integration tests require a loopback disposable test database.");
        }
    }

    @BeforeEach
    void requireNoExistingAdministrators() {
        assertFalse(users.existsByRole(UserRole.ADMIN), "Use a fresh disposable database, not existing application data.");
    }

    @AfterEach
    void cleanFixtures() {
        jdbc.update("DELETE FROM users WHERE username LIKE '" + PREFIX + "%'");
    }

    @Test
    void theLastAdministratorCannotBeDemotedOrDeletedByIdOrBySelfDeletion() {
        User admin = save(UserRole.ADMIN, "only-admin-password");

        assertThrows(LastAdministratorException.class, () -> service.updateUserRole(admin.getId(), UserRole.USER));
        assertThrows(LastAdministratorException.class, () -> service.deleteUserById(admin.getId()));
        assertThrows(LastAdministratorException.class,
            () -> service.deleteUserByUsername(admin.getUsername(), deleteRequest("only-admin-password")));

        assertEquals(UserRole.ADMIN, users.findById(admin.getId()).orElseThrow().getRole());
    }

    @Test
    void anAdministratorCanBeDemotedWhileAnotherRemains() {
        User first = save(UserRole.ADMIN, "first-password");
        User second = save(UserRole.ADMIN, "second-password");

        service.updateUserRole(first.getId(), UserRole.USER);

        assertEquals(UserRole.USER, users.findById(first.getId()).orElseThrow().getRole());
        assertThrows(LastAdministratorException.class, () -> service.deleteUserById(second.getId()));
        assertEquals(1, adminCount());
    }

    @Test
    void mutualDemotionWaitsForTheFirstCommitAndKeepsOneAdministrator() throws Exception {
        User first = save(UserRole.ADMIN, "first-password");
        User second = save(UserRole.ADMIN, "second-password");
        CountDownLatch firstDemoted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<?> firstRequest = executor.submit(() -> transactions.executeWithoutResult(status -> {
                service.updateUserRole(second.getId(), UserRole.USER);
                firstDemoted.countDown();
                await(releaseFirst);
            }));
            try {
                assertTrue(firstDemoted.await(10, TimeUnit.SECONDS));
                Future<?> secondRequest = executor.submit(() -> service.updateUserRole(first.getId(), UserRole.USER));
                assertThrows(TimeoutException.class, () -> secondRequest.get(1, TimeUnit.SECONDS),
                    "The second request must wait for the first transaction's administrator lock.");
                releaseFirst.countDown();
                firstRequest.get(10, TimeUnit.SECONDS);
                var error = assertThrows(ExecutionException.class, () -> secondRequest.get(10, TimeUnit.SECONDS));
                assertInstanceOf(LastAdministratorException.class, error.getCause());
            } finally {
                releaseFirst.countDown();
            }
        }

        assertEquals(1, adminCount());
        assertEquals(UserRole.ADMIN, users.findById(first.getId()).orElseThrow().getRole());
    }

    @Test
    void selfDeletionWaitingOnAConcurrentDeletionReportsNotFound() throws Exception {
        save(UserRole.ADMIN, "admin-password");
        User member = save(UserRole.USER, "member-password");
        CountDownLatch adminDeleted = new CountDownLatch(1);
        CountDownLatch releaseAdmin = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<?> adminRequest = executor.submit(() -> transactions.executeWithoutResult(status -> {
                service.deleteUserById(member.getId());
                adminDeleted.countDown();
                await(releaseAdmin);
            }));
            try {
                assertTrue(adminDeleted.await(10, TimeUnit.SECONDS));
                Future<?> selfRequest = executor.submit(
                    () -> service.deleteUserByUsername(member.getUsername(), deleteRequest("member-password")));
                assertThrows(TimeoutException.class, () -> selfRequest.get(1, TimeUnit.SECONDS),
                    "Self-deletion must wait for the administrator lock after verifying the password.");
                releaseAdmin.countDown();
                adminRequest.get(10, TimeUnit.SECONDS);
                var error = assertThrows(ExecutionException.class, () -> selfRequest.get(10, TimeUnit.SECONDS));
                assertInstanceOf(UserNotFoundException.class, error.getCause());
            } finally {
                releaseAdmin.countDown();
            }
        }

        assertTrue(users.findById(member.getId()).isEmpty());
        assertEquals(1, adminCount());
    }

    @Test
    void aProfileUpdateCommittingAfterPromotionAndDemotionDoesNotRevertTheRole() throws Exception {
        User admin = save(UserRole.ADMIN, "admin-password");
        User member = save(UserRole.USER, "member-password");
        CountDownLatch profileRead = new CountDownLatch(1);
        CountDownLatch releaseProfile = new CountDownLatch(1);

        try (var executor = Executors.newSingleThreadExecutor()) {
            Future<?> profileUpdate = executor.submit(() -> transactions.executeWithoutResult(status -> {
                UpdateUserRequest request = new UpdateUserRequest();
                request.setName("Renamed member");
                request.setEmail(member.getEmail());
                service.updateUserByUsername(member.getUsername(), request);
                profileRead.countDown();
                await(releaseProfile);
            }));
            try {
                assertTrue(profileRead.await(10, TimeUnit.SECONDS));
                service.updateUserRole(member.getId(), UserRole.ADMIN);
                service.updateUserRole(admin.getId(), UserRole.USER);
            } finally {
                releaseProfile.countDown();
            }
            profileUpdate.get(10, TimeUnit.SECONDS);
        }

        User reloaded = users.findById(member.getId()).orElseThrow();
        assertEquals(UserRole.ADMIN, reloaded.getRole());
        assertEquals("Renamed member", reloaded.getName());
        assertEquals(1, adminCount());
    }

    @Test
    void simultaneousMutualDemotionsNeverRemoveEveryAdministrator() throws Exception {
        for (int round = 0; round < 5; round++) {
            User first = save(UserRole.ADMIN, "first-password");
            User second = save(UserRole.ADMIN, "second-password");
            CountDownLatch start = new CountDownLatch(1);
            int succeeded = 0;
            try (var executor = Executors.newFixedThreadPool(2)) {
                Future<?> a = executor.submit(() -> { await(start); service.updateUserRole(second.getId(), UserRole.USER); });
                Future<?> b = executor.submit(() -> { await(start); service.updateUserRole(first.getId(), UserRole.USER); });
                start.countDown();
                for (Future<?> request : new Future<?>[] {a, b}) {
                    try {
                        request.get(30, TimeUnit.SECONDS);
                        succeeded++;
                    } catch (ExecutionException error) {
                        assertInstanceOf(LastAdministratorException.class, error.getCause());
                    }
                }
            }
            assertEquals(1, succeeded);
            assertEquals(1, adminCount());
            cleanFixtures();
        }
    }

    private long adminCount() {
        return users.findAll().stream()
            .filter(user -> user.getUsername().startsWith(PREFIX) && user.getRole() == UserRole.ADMIN)
            .count();
    }

    private User save(UserRole role, String password) {
        String suffix = UUID.randomUUID().toString().substring(0, 12);
        User user = new User();
        user.setUsername(PREFIX + suffix);
        user.setEmail(suffix + "@example.test");
        user.setName("Guard test");
        user.setPassword(encoder.encode(password));
        user.setRole(role);
        return users.saveAndFlush(user);
    }

    private static DeleteUserRequest deleteRequest(String password) {
        DeleteUserRequest request = new DeleteUserRequest();
        request.setPassword(password);
        return request;
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Test timed out");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(error);
        }
    }
}
