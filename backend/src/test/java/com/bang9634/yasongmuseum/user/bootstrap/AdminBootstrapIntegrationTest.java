package com.bang9634.yasongmuseum.user.bootstrap;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.CharBuffer;
import java.sql.DriverManager;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.bang9634.yasongmuseum.common.security.JwtTokenProvider;
import com.bang9634.yasongmuseum.user.entity.User;
import com.bang9634.yasongmuseum.user.entity.UserRole;
import com.bang9634.yasongmuseum.user.repository.UserRepository;

import jakarta.validation.Validator;

@SpringBootTest(properties = "spring.profiles.active=prod")
@EnabledIfEnvironmentVariable(named = "BOOTSTRAP_INTEGRATION_TESTS", matches = "true")
class AdminBootstrapIntegrationTest {
    private static ConfigurableApplicationContext bootstrap;
    @Autowired UserRepository users;
    @Autowired ConfigurableApplicationContext normal;
    private AdminBootstrapService service;
    private PasswordEncoder encoder;

    @DynamicPropertySource
    static void requireDisposableDatabase(DynamicPropertyRegistry properties) {
        String url = System.getenv("DB_URL");
        if (url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/(yasongmuseum_ci|yasong_bootstrap_test_[a-zA-Z0-9_]+)(\\?.*)?")) {
            throw new IllegalStateException("Bootstrap integration tests require a loopback disposable test database.");
        }
    }

    @AfterAll
    static void closeBootstrap() {
        if (bootstrap != null) bootstrap.close();
    }

    @BeforeEach
    void prepare() {
        assertEquals(0, users.count(), "Use a fresh disposable database, not existing application data.");
        if (bootstrap == null) bootstrap = AdminBootstrapCommand.startContext(System.getenv());
        service = bootstrap.getBean(AdminBootstrapService.class);
        encoder = bootstrap.getBean(PasswordEncoder.class);
    }

    @AfterEach
    void cleanCreatedFixtures() {
        new JdbcTemplate(normal.getBean(DataSource.class)).update("DELETE FROM users WHERE username LIKE 'bootstrap-test-%'");
    }

    @Test
    void normalProdStartupHasNoAdministratorAndDoesNotLoadBootstrapComponents() {
        assertFalse(users.existsByRole(UserRole.ADMIN));
        assertTrue(normal.getBeansOfType(AdminBootstrapService.class).isEmpty());
        assertFalse(bootstrap instanceof WebServerApplicationContext);
        assertTrue(bootstrap.getBeansOfType(JwtTokenProvider.class).isEmpty());
        assertFalse(bootstrap.containsBean("securityFilterChain"));
    }

    @Test
    void explicitCreationPersistsOneHashedAdministratorAndNormalPasswordVerificationWorks() {
        char[] password = password();
        var details = details();
        service.create(details, password);
        User saved = users.findByUsername(details.username()).orElseThrow();
        assertEquals(UserRole.ADMIN, saved.getRole());
        assertNotEquals(new String(password), saved.getPassword());
        assertTrue(encoder.matches(CharBuffer.wrap(password), saved.getPassword()));
        assertEquals(1, users.count());
        assertNotNull(saved.getCreatedAt());
    }

    @Test
    void anExistingAdministratorIsNeverOverwrittenOrDuplicated() {
        var first = details();
        service.create(first, password());
        String hash = users.findByUsername(first.username()).orElseThrow().getPassword();
        assertThrows(AdminBootstrapService.Rejected.class, () -> service.create(details(), password()));
        assertEquals(1, users.count());
        assertEquals(hash, users.findByUsername(first.username()).orElseThrow().getPassword());
    }

    @Test
    void matchingOrdinaryAccountsAreNotPromotedOrReset() {
        var original = ordinaryUser();
        String hash = original.getPassword();
        var sameUsername = new AdminBootstrapService.Details(original.getUsername(), "other@example.test", "Other");
        var sameEmail = new AdminBootstrapService.Details(details().username(), original.getEmail(), "Other");
        assertThrows(AdminBootstrapService.Rejected.class, () -> service.create(sameUsername, password()));
        assertThrows(AdminBootstrapService.Rejected.class, () -> service.create(sameEmail, password()));
        var retained = users.findById(original.getId()).orElseThrow();
        assertEquals(UserRole.USER, retained.getRole());
        assertEquals(hash, retained.getPassword());
        assertEquals(1, users.count());
    }

    @Test
    void commitFailureRollsBackTheNewAccountAndReleasesTheDatabaseLock() {
        PasswordEncoder failing = new PasswordEncoder() {
            public String encode(CharSequence raw) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    public void beforeCommit(boolean readOnly) {
                        throw new IllegalStateException("Disposable test commit failure");
                    }
                });
                return encoder.encode(raw);
            }
            public boolean matches(CharSequence raw, String encoded) { return encoder.matches(raw, encoded); }
        };
        assertThrows(IllegalStateException.class, () -> serviceWith(failing).create(details(), password()));
        assertEquals(0, users.count());
        service.create(details(), password());
        assertEquals(1, users.count());
    }

    @Test
    void anotherConnectionCannotBootstrapWhileTheFirstTransactionIsCommitting() throws Exception {
        CountDownLatch atCommit = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        PasswordEncoder blocking = new PasswordEncoder() {
            public String encode(CharSequence raw) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    public void beforeCommit(boolean readOnly) {
                        atCommit.countDown();
                        try {
                            if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Test timed out");
                        } catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
                    }
                });
                return encoder.encode(raw);
            }
            public boolean matches(CharSequence raw, String encoded) { return encoder.matches(raw, encoded); }
        };
        try (var executor = Executors.newSingleThreadExecutor()) {
            var result = executor.submit(() -> serviceWith(blocking).create(details(), password()));
            try {
                assertTrue(atCommit.await(10, TimeUnit.SECONDS));
                try (var connection = DriverManager.getConnection(System.getenv("DB_URL"), System.getenv("DB_USERNAME"), System.getenv("DB_PASSWORD"));
                     var statement = connection.createStatement();
                     var row = statement.executeQuery("SELECT GET_LOCK(CONCAT('yasong-admin-bootstrap:', MD5(DATABASE())), 0)")) {
                    assertTrue(row.next());
                    assertEquals(0, row.getInt(1), "Lock must remain held through the commit phase.");
                }
            } finally { release.countDown(); }
            result.get(10, TimeUnit.SECONDS);
        }
        assertEquals(1, users.count());
        assertThrows(AdminBootstrapService.Rejected.class, () -> service.create(details(), password()));
    }

    private AdminBootstrapService serviceWith(PasswordEncoder passwordEncoder) {
        return new AdminBootstrapService(bootstrap.getBean(UserRepository.class), passwordEncoder,
            bootstrap.getBean(Validator.class), bootstrap.getBean(DataSource.class),
            bootstrap.getBean(PlatformTransactionManager.class));
    }

    private User ordinaryUser() {
        var details = details();
        var user = new User();
        user.setUsername(details.username()); user.setEmail(details.email()); user.setName(details.name());
        user.setPassword(encoder.encode(CharBuffer.wrap(password()))); user.setRole(UserRole.USER);
        return users.saveAndFlush(user);
    }

    private static AdminBootstrapService.Details details() {
        String suffix = UUID.randomUUID().toString().substring(0, 12);
        return new AdminBootstrapService.Details("bootstrap-test-" + suffix, suffix + "@example.test", "Test owner");
    }

    private static char[] password() {
        return ("disposable-" + UUID.randomUUID()).toCharArray();
    }
}
