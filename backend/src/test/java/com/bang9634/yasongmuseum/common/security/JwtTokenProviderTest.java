package com.bang9634.yasongmuseum.common.security;

import static org.junit.jupiter.api.Assertions.*;

import java.security.SecureRandom;
import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.bang9634.yasongmuseum.common.config.InvalidStartupConfigurationException;
import com.bang9634.yasongmuseum.user.entity.UserRole;

@ExtendWith(OutputCaptureExtension.class)
class JwtTokenProviderTest {

    @Configuration(proxyBeanMethods = false)
    @Import(JwtTokenProvider.class)
    static class LazyJwtConfiguration {
        @Bean
        static LazyInitializationBeanFactoryPostProcessor lazyInitialization() {
            return new LazyInitializationBeanFactoryPostProcessor();
        }
    }

    /** Ephemeral test-only key; never a real secret. */
    private static String randomKey(int bytes) {
        byte[] key = new byte[bytes];
        new SecureRandom().nextBytes(key);
        return Base64.getEncoder().encodeToString(key);
    }

    /** Mirrors the application: lazy initialization is enabled globally. */
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withInitializer(context -> context.addBeanFactoryPostProcessor(new LazyInitializationBeanFactoryPostProcessor()))
        .withUserConfiguration(JwtTokenProvider.class)
        .withPropertyValues("jwt.expiration=60000");

    private static InvalidStartupConfigurationException rejection(String secret) {
        return assertThrows(InvalidStartupConfigurationException.class, () -> new JwtTokenProvider(secret, 60000));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void aMissingKeyIsRejected(String secret) {
        assertTrue(rejection(secret).getMessage().contains("not configured"));
        assertTrue(rejection(null).getMessage().contains("not configured"));
    }

    @Test
    void aNonBase64KeyIsRejectedWithoutEchoingIt() {
        String secret = "CHANGE-THIS-TO-YOUR-SECRET-KEY-IN-PROFILE-SPECIFIC-FILES";
        InvalidStartupConfigurationException error = rejection(secret);
        assertTrue(error.getMessage().contains("not valid Base64"));
        assertFalse(error.getMessage().contains(secret));
        assertFalse(error.getAction().contains(secret));
        assertNull(error.getCause());
    }

    @Test
    void anUnsetRepositoryPlaceholderMeansNotConfigured() {
        assertTrue(rejection("${JWT_SECRET}").getMessage().contains("not configured"));
    }

    @Test
    void anUndefinedPlaceholderInsideTheKeyIsAFormatErrorWithoutEchoingIt() {
        String secret = randomKey(48) + "${UNDEFINED_TEST_ONLY}";
        InvalidStartupConfigurationException error = rejection(secret);
        assertTrue(error.getMessage().contains("not valid Base64"));
        assertFalse(error.getMessage().contains(secret.substring(0, 16)));
    }

    @Test
    void anUndefinedPlaceholderInTheConfiguredKeyNeverReachesTheStartupFailureOrLog(CapturedOutput output) {
        String visiblePart = randomKey(48);
        String secret = visiblePart + "${UNDEFINED_TEST_ONLY}";
        runner.withPropertyValues("jwt.secret=" + secret).run(context -> {
            assertStartupRejected(context.getStartupFailure(), "not valid Base64");
            for (Throwable cause = context.getStartupFailure(); cause != null; cause = cause.getCause()) {
                assertFalse(String.valueOf(cause.getMessage()).contains(visiblePart), cause.getClass().getName());
            }
        });

        SpringApplication application = new SpringApplication(LazyJwtConfiguration.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        assertThrows(RuntimeException.class, () -> application.run(
            // Override SPRING_PROFILES_ACTIVE=prod from CI so only the key validation is exercised.
            "--spring.config.name=jwt-token-provider-test", "--spring.profiles.active=jwt-test",
            "--jwt.expiration=60000", "--jwt.secret=" + secret).close());
        assertTrue(output.getAll().contains("not valid Base64"), "startup failure should be reported");
        assertFalse(output.getAll().contains(visiblePart), "the key must not be logged");
        assertFalse(output.getAll().contains("UNDEFINED_TEST_ONLY"), "the raw value must not be logged");
    }

    @Test
    void aShortKeyIsRejectedWithoutRevealingItsLength() {
        String secret = randomKey(31);
        InvalidStartupConfigurationException error = rejection(secret);
        assertTrue(error.getMessage().contains("at least 32 bytes"));
        assertFalse(error.getMessage().contains("31"));
        assertFalse(error.getMessage().contains("248"));
        assertFalse(error.getMessage().contains(secret));
    }

    @Test
    void aValidKeySignsAndVerifiesTokens() {
        JwtTokenProvider provider = new JwtTokenProvider(randomKey(32), 60000);
        String token = provider.createToken("tester", 7L, UserRole.ADMIN);
        assertTrue(provider.validateToken(token));
        assertEquals("tester", provider.getUsername(token));
        assertEquals(UserRole.ADMIN, provider.getRole(token));
        assertFalse(new JwtTokenProvider(randomKey(64), 60000).validateToken(token));
    }

    @Test
    void theContextFailsAtStartupDespiteLazyInitializationWhenTheKeyIsMissing() {
        // Explicitly empty: an unset property would otherwise resolve from a JWT_SECRET environment variable (as in CI).
        runner.withPropertyValues("jwt.secret=")
            .run(context -> assertStartupRejected(context.getStartupFailure(), "not configured"));
    }

    @Test
    void theContextFailsAtStartupDespiteLazyInitializationWhenTheKeyIsNotBase64() {
        runner.withPropertyValues("jwt.secret=not*base64*value")
            .run(context -> assertStartupRejected(context.getStartupFailure(), "not valid Base64"));
    }

    @Test
    void theContextFailsAtStartupDespiteLazyInitializationWhenTheKeyIsTooShort() {
        runner.withPropertyValues("jwt.secret=" + randomKey(16))
            .run(context -> assertStartupRejected(context.getStartupFailure(), "too short"));
    }

    @Test
    void theContextStartsWithAValidKey() {
        runner.withPropertyValues("jwt.secret=" + randomKey(64)).run(context -> {
            assertNull(context.getStartupFailure());
            assertNotNull(context.getBean(JwtTokenProvider.class));
        });
    }

    private static void assertStartupRejected(Throwable failure, String expected) {
        assertNotNull(failure, "context should fail to start");
        Throwable cause = failure;
        while (cause != null && !(cause instanceof InvalidStartupConfigurationException)) {
            cause = cause.getCause();
        }
        assertNotNull(cause, "startup failure should be caused by the key validation");
        assertTrue(cause.getMessage().contains(expected), cause.getMessage());
    }
}
