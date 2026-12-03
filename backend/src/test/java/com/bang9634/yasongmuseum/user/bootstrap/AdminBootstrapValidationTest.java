package com.bang9634.yasongmuseum.user.bootstrap;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Map;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;

import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;

class AdminBootstrapValidationTest {
    private static final ValidatorFactory VALIDATION = Validation.buildDefaultValidatorFactory();
    private final DataSource dataSource = mock(DataSource.class);
    private final AdminBootstrapService service = new AdminBootstrapService(null, mock(PasswordEncoder.class),
            VALIDATION.getValidator(), dataSource, mock(PlatformTransactionManager.class));

    @AfterAll
    static void closeValidation() {
        VALIDATION.close();
    }

    @Test
    void requiredAndMalformedDetailsNeverReachTheDatabase() {
        for (var details : new AdminBootstrapService.Details[] {
                new AdminBootstrapService.Details(null, "owner@example.test", "Owner"),
                new AdminBootstrapService.Details("ab", "owner@example.test", "Owner"),
                new AdminBootstrapService.Details("owner", "not-an-email", "Owner"),
                new AdminBootstrapService.Details("owner", "owner@example.test", " ")}) {
            assertThrows(AdminBootstrapService.Rejected.class,
                () -> service.create(details, "disposable-test-password".toCharArray()));
        }
        verifyNoInteractions(dataSource);
    }

    @Test
    void emptyWeakAndBcryptTruncatedPasswordsNeverReachTheDatabase() {
        var details = new AdminBootstrapService.Details("owner", "owner@example.test", "Owner");
        for (char[] password : new char[][] {null, new char[0], "short".toCharArray(), "😀".repeat(6).toCharArray(),
                "            ".toCharArray(), "a".repeat(73).toCharArray(), "가".repeat(25).toCharArray()}) {
            assertThrows(AdminBootstrapService.Rejected.class, () -> service.create(details, password));
        }
        verifyNoInteractions(dataSource);
    }

    @Test
    void bootstrapRequiresExplicitDatabaseConfigurationWithoutLocalDefaults() {
        assertThrows(AdminBootstrapService.Rejected.class, () -> AdminBootstrapCommand.startContext(Map.of()));
        assertThrows(AdminBootstrapService.Rejected.class, () -> AdminBootstrapCommand.startContext(Map.of(
            "DB_URL", "jdbc:mysql://example.invalid/test", "DB_USERNAME", "test", "DB_PASSWORD", "")));
        assertThrows(AdminBootstrapService.Rejected.class, () -> AdminBootstrapCommand.startContext(Map.of(
            "DB_URL", "jdbc:other:test", "DB_USERNAME", "test", "DB_PASSWORD", "disposable-test-only")));
    }

    @Test
    void accountAndPasswordArgumentsAreNotAcceptedOrEchoed() {
        var previous = System.err;
        var output = new java.io.ByteArrayOutputStream();
        try {
            System.setErr(new java.io.PrintStream(output));
            assertEquals(2, AdminBootstrapCommand.run(new String[] {"--bootstrap-admin", "--password=disposable-test-only"}));
            assertFalse(output.toString().contains("disposable-test-only"));
        } finally {
            System.setErr(previous);
        }
    }
}
