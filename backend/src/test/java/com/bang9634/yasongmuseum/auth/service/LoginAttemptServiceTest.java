package com.bang9634.yasongmuseum.auth.service;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

class LoginAttemptServiceTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));

    private LoginAttemptService service(int maxTrackedKeys) {
        return new LoginAttemptService(clock, maxTrackedKeys);
    }

    private static void fail(LoginAttemptService service, String ip, String username, int times) {
        for (int i = 0; i < times; i++) {
            service.loginFailed(ip, username);
        }
    }

    private static List<String> blockEvents(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(LoginAttemptService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list.stream()
            .filter(event -> event.getLevel() == Level.WARN)
            .map(ILoggingEvent::getFormattedMessage)
            .filter(message -> message.startsWith("Login block started"))
            .toList();
    }

    @Test
    void addressBlockIsLoggedOnceWithAddressAndWithoutAccountName() {
        LoginAttemptService service = service(100);

        List<String> events = blockEvents(() -> {
            for (int i = 0; i < 8; i++) {
                service.loginFailed("198.51.100.7", "secret-account-" + i);
            }
        });

        assertEquals(List.of("Login block started: key=ip clientAddress=198.51.100.7 durationMinutes=15"), events);
    }

    @Test
    void accountBlockIsLoggedOnceWithTriggeringAddressAndWithoutAccountName() {
        LoginAttemptService service = service(100);

        List<String> events = blockEvents(() -> {
            for (int i = 0; i < 8; i++) {
                service.loginFailed("198.51.100." + i, "Secret-Account");
            }
        });

        assertEquals(List.of("Login block started: key=username clientAddress=198.51.100.4 durationMinutes=15"), events);
        events.forEach(message -> assertFalse(message.toLowerCase().contains("secret-account"), message));
    }

    @Test
    void aNewBlockAfterExpiryIsLoggedAgain() {
        LoginAttemptService service = service(100);

        List<String> events = blockEvents(() -> {
            fail(service, "198.51.100.8", "a", 1);
            fail(service, "198.51.100.8", "b", 4);
            clock.advance(LoginAttemptService.BLOCK_DURATION.plusSeconds(1));
            fail(service, "198.51.100.8", "c", 1);
            fail(service, "198.51.100.8", "d", 4);
        });

        assertEquals(2, events.size(), events.toString());
    }

    @Test
    void anAddressIsBlockedAfterFiveFailuresAcrossUsernames() {
        LoginAttemptService service = service(100);
        for (int i = 0; i < 4; i++) {
            service.loginFailed("198.51.100.1", "user" + i);
        }
        assertFalse(service.isIpBlocked("198.51.100.1"));

        service.loginFailed("198.51.100.1", "user4");

        assertTrue(service.isIpBlocked("198.51.100.1"));
        assertFalse(service.isIpBlocked("198.51.100.2"));
        assertEquals(15, service.getRemainingBlockTime("198.51.100.1", true));
    }

    @Test
    void aUsernameIsBlockedAfterFiveFailuresAcrossAddresses() {
        LoginAttemptService service = service(100);
        for (int i = 0; i < 4; i++) {
            service.loginFailed("198.51.100." + i, "target");
        }
        assertFalse(service.isUsernameBlocked("target"));

        service.loginFailed("198.51.100.9", "target");

        assertTrue(service.isUsernameBlocked("target"));
        assertFalse(service.isIpBlocked("198.51.100.9"));
    }

    @Test
    void usernameVariantsOfTheSameAccountShareOneCounter() {
        LoginAttemptService service = service(100);
        String[] variants = {"Admin", "admin", " admin", "ADMIN ", "\tAdMiN"};
        for (int i = 0; i < variants.length; i++) {
            service.loginFailed("198.51.100." + i, variants[i]);
        }

        assertTrue(service.isUsernameBlocked("admin"));
        assertTrue(service.isUsernameBlocked(" ADMIN"));
        assertEquals(15, service.getRemainingBlockTime("Admin", false));
        assertEquals(1, service.trackedUsernameCount());

        service.loginSucceeded("198.51.100.9", "ADMIN");
        assertFalse(service.isUsernameBlocked("admin"));
    }

    @Test
    void usernameKeysUseLocaleIndependentLowerCase() {
        assertEquals("title", LoginAttemptService.usernameKey("  TITLE "));
        assertEquals("", LoginAttemptService.usernameKey(null));
    }

    @Test
    void blocksLiftFifteenMinutesAfterTheFirstFailure() {
        LoginAttemptService service = service(100);
        fail(service, "198.51.100.1", "target", 5);

        clock.advance(Duration.ofMinutes(10));
        assertTrue(service.isIpBlocked("198.51.100.1"));
        assertEquals(5, service.getRemainingBlockTime("target", false));

        clock.advance(Duration.ofMinutes(5).plusSeconds(1));
        assertFalse(service.isIpBlocked("198.51.100.1"));
        assertFalse(service.isUsernameBlocked("target"));
        assertEquals(0, service.getRemainingBlockTime("target", false));
    }

    @Test
    void successfulLoginClearsBothCounters() {
        LoginAttemptService service = service(100);
        fail(service, "198.51.100.1", "target", 4);

        service.loginSucceeded("198.51.100.1", "target");
        service.loginFailed("198.51.100.1", "target");

        assertFalse(service.isIpBlocked("198.51.100.1"));
        assertFalse(service.isUsernameBlocked("target"));
    }

    @Test
    void scheduledCleanupRemovesOnlyExpiredEntries() {
        LoginAttemptService service = service(100);
        service.loginFailed("198.51.100.1", "old");
        clock.advance(Duration.ofMinutes(10));
        service.loginFailed("198.51.100.2", "recent");

        clock.advance(Duration.ofMinutes(6));
        service.removeExpiredAttempts();

        assertEquals(1, service.trackedIpCount());
        assertEquals(1, service.trackedUsernameCount());

        clock.advance(Duration.ofMinutes(10));
        service.removeExpiredAttempts();

        assertEquals(0, service.trackedIpCount());
        assertEquals(0, service.trackedUsernameCount());
    }

    @Test
    void trackedKeysAreBoundedByEvictingUnblockedEntries() {
        LoginAttemptService service = service(3);
        for (int i = 0; i < 10; i++) {
            service.loginFailed("198.51.100." + i, "user" + i);
            clock.advance(Duration.ofSeconds(1));
        }

        assertEquals(3, service.trackedIpCount());
        assertEquals(3, service.trackedUsernameCount());
    }

    @Test
    void fillingTheTableDoesNotLiftAnActiveBlock() {
        LoginAttemptService service = service(3);
        fail(service, "198.51.100.1", "target", 5);

        for (int i = 0; i < 50; i++) {
            clock.advance(Duration.ofSeconds(1));
            service.loginFailed("203.0.113." + i, "other" + i);
        }

        assertTrue(service.isUsernameBlocked("target"));
        assertTrue(service.isIpBlocked("198.51.100.1"));
        assertEquals(3, service.trackedUsernameCount());
    }

    @Test
    void aTableFullOfActiveBlocksKeepsThemAll() {
        LoginAttemptService service = service(2);
        fail(service, "198.51.100.1", "first", 5);
        fail(service, "198.51.100.2", "second", 5);

        service.loginFailed("198.51.100.3", "third");

        assertTrue(service.isUsernameBlocked("first"));
        assertTrue(service.isUsernameBlocked("second"));
        assertTrue(service.isIpBlocked("198.51.100.1"));
        assertTrue(service.isIpBlocked("198.51.100.2"));
        assertEquals(2, service.trackedUsernameCount());
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
