package com.bang9634.yasongmuseum.auth.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import lombok.extern.slf4j.Slf4j;

/**
 * Service for tracking and preventing brute-force login attempts.
 * Implements IP-based and account-based rate limiting.
 *
 * <p>Each key may fail {@value #MAX_ATTEMPTS} times within a window of
 * {@link #BLOCK_DURATION} that starts at its first failure. Expired entries are
 * removed periodically, and each table holds at most a fixed number of keys.
 * When a table is full, only keys that are not currently blocked can be evicted,
 * so filling the table never lifts an active block.</p>
 *
 * <p>Username keys are trimmed and lower-cased ({@link Locale#ROOT}) so that spellings the
 * database resolves to the same account share one counter.</p>
 *
 * <p>Design trade-offs (intentional):</p>
 * <ul>
 *   <li>The block check and the failure record are separate steps, so a concurrent burst
 *       may record a few failures beyond the limit before the block takes effect.</li>
 *   <li>When a table is full of active blocks, a new key is not tracked until space frees
 *       up; existing blocks are kept rather than evicted.</li>
 * </ul>
 */
@Service
@Slf4j
public class LoginAttemptService {

    static final int MAX_ATTEMPTS = 5;
    static final Duration BLOCK_DURATION = Duration.ofMinutes(15);
    static final int DEFAULT_MAX_TRACKED_KEYS = 10_000;

    private final Clock clock;
    private final AttemptTable ipAttempts;
    private final AttemptTable usernameAttempts;

    @Autowired
    public LoginAttemptService() {
        this(Clock.systemUTC(), DEFAULT_MAX_TRACKED_KEYS);
    }

    LoginAttemptService(Clock clock, int maxTrackedKeys) {
        if (maxTrackedKeys < 1) {
            throw new IllegalArgumentException("maxTrackedKeys must be positive");
        }
        this.clock = clock;
        this.ipAttempts = new AttemptTable("IP", maxTrackedKeys);
        this.usernameAttempts = new AttemptTable("username", maxTrackedKeys);
    }

    /**
     * Check if IP is blocked due to too many failed attempts
     */
    public boolean isIpBlocked(String ipAddress) {
        return ipAttempts.isBlocked(ipAddress, clock.instant());
    }

    /**
     * Check if username is blocked due to too many failed attempts
     */
    public boolean isUsernameBlocked(String username) {
        return usernameAttempts.isBlocked(usernameKey(username), clock.instant());
    }

    /**
     * Record a failed login attempt.
     *
     * @param ipAddress client address as resolved by the servlet container ({@code request.getRemoteAddr()})
     */
    public void loginFailed(String ipAddress, String username) {
        Instant now = clock.instant();
        int ipCount = ipAttempts.recordFailure(ipAddress, now);
        int usernameCount = usernameAttempts.recordFailure(usernameKey(username), now);

        // Account names stay out of the application log; the login log table records them.
        log.info("Failed login attempt: addressAttempts={}, accountAttempts={}", ipCount, usernameCount);
        // One event per block, written when a key reaches the limit, so operators can see where
        // repeated failures come from. Rejected attempts during the block are not logged again.
        if (ipCount == MAX_ATTEMPTS) {
            logBlockStarted("ip", ipAddress);
        }
        if (usernameCount == MAX_ATTEMPTS) {
            logBlockStarted("username", ipAddress);
        }
    }

    private static void logBlockStarted(String kind, String clientAddress) {
        log.warn("Login block started: key={} clientAddress={} durationMinutes={}",
            kind, clientAddress, BLOCK_DURATION.toMinutes());
    }

    /**
     * Clear attempts on successful login
     */
    public void loginSucceeded(String ipAddress, String username) {
        ipAttempts.remove(ipAddress);
        usernameAttempts.remove(usernameKey(username));
        log.debug("Login succeeded; cleared failed attempt counters");
    }

    /**
     * Get remaining time in minutes for blocked IP/username
     */
    public int getRemainingBlockTime(String key, boolean isIp) {
        Instant now = clock.instant();
        AttemptTable table = isIp ? ipAttempts : usernameAttempts;
        return table.find(isIp ? key : usernameKey(key), now)
            .map(attempt -> {
                long minutesElapsed = Duration.between(attempt.firstAttemptTime(), now).toMinutes();
                return (int) Math.max(0, BLOCK_DURATION.toMinutes() - minutesElapsed);
            })
            .orElse(0);
    }

    /**
     * Removes entries whose window has ended so that idle keys do not stay in memory.
     */
    @Scheduled(initialDelayString = "${auth.login-attempts.cleanup-interval:PT1M}",
            fixedDelayString = "${auth.login-attempts.cleanup-interval:PT1M}")
    public void removeExpiredAttempts() {
        Instant now = clock.instant();
        int removed = ipAttempts.removeExpired(now) + usernameAttempts.removeExpired(now);
        if (removed > 0) {
            log.debug("Removed {} expired login attempt entries", removed);
        }
    }

    /**
     * Counter key for a username: trimmed and lower-cased with {@link Locale#ROOT}.
     */
    static String usernameKey(String username) {
        return username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
    }

    int trackedIpCount() {
        return ipAttempts.size();
    }

    int trackedUsernameCount() {
        return usernameAttempts.size();
    }

    /**
     * Immutable snapshot of failures for one key; replaced on every update.
     */
    private record LoginAttempt(int attemptCount, Instant firstAttemptTime) {

        boolean isExpired(Instant now) {
            return now.isAfter(firstAttemptTime.plus(BLOCK_DURATION));
        }

        boolean isBlocked(Instant now) {
            return attemptCount >= MAX_ATTEMPTS && !isExpired(now);
        }
    }

    /**
     * Bounded attempt table. All access is synchronized on the table; login traffic is
     * low enough that a single lock keeps the size bound and eviction rules simple and exact.
     */
    private static final class AttemptTable {
        private final String label;
        private final int maxKeys;
        private final Map<String, LoginAttempt> attempts = new HashMap<>();

        AttemptTable(String label, int maxKeys) {
            this.label = label;
            this.maxKeys = maxKeys;
        }

        synchronized boolean isBlocked(String key, Instant now) {
            return find(key, now).map(attempt -> attempt.isBlocked(now)).orElse(false);
        }

        synchronized Optional<LoginAttempt> find(String key, Instant now) {
            LoginAttempt attempt = attempts.get(key);
            if (attempt == null) {
                return Optional.empty();
            }
            if (attempt.isExpired(now)) {
                attempts.remove(key);
                return Optional.empty();
            }
            return Optional.of(attempt);
        }

        synchronized int recordFailure(String key, Instant now) {
            LoginAttempt current = find(key, now).orElse(null);
            if (current != null) {
                LoginAttempt updated = new LoginAttempt(current.attemptCount() + 1, current.firstAttemptTime());
                attempts.put(key, updated);
                return updated.attemptCount();
            }
            if (attempts.size() >= maxKeys && !makeRoom(now)) {
                // Every tracked key is currently blocked. Keep those blocks rather than
                // dropping one; the new key is not tracked until space frees up.
                log.warn("Login attempt table for {} is full of active blocks; not tracking a new key", label);
                return 1;
            }
            attempts.put(key, new LoginAttempt(1, now));
            return 1;
        }

        synchronized void remove(String key) {
            attempts.remove(key);
        }

        synchronized int removeExpired(Instant now) {
            int before = attempts.size();
            attempts.values().removeIf(attempt -> attempt.isExpired(now));
            return before - attempts.size();
        }

        synchronized int size() {
            return attempts.size();
        }

        /**
         * Frees one slot: drops expired entries first, otherwise evicts the unblocked entry
         * closest to expiry. Blocked entries are never evicted.
         */
        private boolean makeRoom(Instant now) {
            if (removeExpired(now) > 0) {
                return true;
            }
            return attempts.entrySet().stream()
                .filter(entry -> !entry.getValue().isBlocked(now))
                .min(Comparator.comparing(entry -> entry.getValue().firstAttemptTime()))
                .map(entry -> attempts.remove(entry.getKey()) != null)
                .orElse(false);
        }
    }
}
