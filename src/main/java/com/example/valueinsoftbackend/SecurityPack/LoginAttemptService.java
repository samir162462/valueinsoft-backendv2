package com.example.valueinsoftbackend.SecurityPack;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.net.InetAddress;
import java.util.Locale;

/**
 * P1-5: brute-force / credential-stuffing protection for the authentication endpoint.
 *
 * <p>Tracks failed login attempts per username AND per client IP in memory. After
 * {@code maxAttempts} failures inside a rolling {@code window}, the key is locked for
 * {@code lockout}. A successful login resets both counters.</p>
 *
 * <p>In-memory means per-instance: adequate for single-instance / low-instance deployments.
 * For horizontal scaling, back this with Redis (already a project dependency) — the public
 * API here ({@link #assertNotLocked}, {@link #recordFailure}, {@link #reset}) stays the same.</p>
 *
 * <p>Set {@code vls.security.login.rate-limit.enforce=false} to run in log-only mode (counts and
 * logs, never blocks) for safe threshold calibration before enabling enforcement.</p>
 */
@Service
@Slf4j
public class LoginAttemptService {

    private static final int MAX_KEY_COMPONENT_LENGTH = 128;

    private final boolean enabled;
    private final boolean enforce;
    private final int maxAttempts;
    private final Duration window;
    private final Duration lockout;
    private final Clock clock;

    private final Cache<String, Counter> counters;

    @Autowired
    public LoginAttemptService(
            @Value("${vls.security.login.rate-limit.enabled:true}") boolean enabled,
            @Value("${vls.security.login.rate-limit.enforce:true}") boolean enforce,
            @Value("${vls.security.login.rate-limit.max-attempts:5}") int maxAttempts,
            @Value("${vls.security.login.rate-limit.window-seconds:300}") long windowSeconds,
            @Value("${vls.security.login.rate-limit.lockout-seconds:900}") long lockoutSeconds,
            @Value("${vls.security.login.rate-limit.maximum-keys:50000}") long maximumKeys,
            @Value("${vls.security.login.rate-limit.retention-seconds:960}") long retentionSeconds,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this(enabled, enforce, maxAttempts,
                Duration.ofSeconds(windowSeconds), Duration.ofSeconds(lockoutSeconds), Clock.systemUTC(),
                maximumKeys, Duration.ofSeconds(retentionSeconds), meterRegistryProvider.getIfAvailable());
    }

    // Visible for testing (deterministic clock + explicit thresholds).
    public LoginAttemptService(boolean enabled, boolean enforce, int maxAttempts,
                               Duration window, Duration lockout, Clock clock) {
        this(enabled, enforce, maxAttempts, window, lockout, clock, 50_000,
                maxDuration(window, lockout).plusSeconds(60), null);
    }

    LoginAttemptService(boolean enabled, boolean enforce, int maxAttempts,
                        Duration window, Duration lockout, Clock clock,
                        long maximumKeys, Duration retention, MeterRegistry meterRegistry) {
        this.enabled = enabled;
        this.enforce = enforce;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.window = window;
        this.lockout = lockout;
        this.clock = clock;
        this.counters = Caffeine.newBuilder()
                .maximumSize(Math.max(1, maximumKeys))
                .expireAfterAccess(normalizeRetention(retention))
                .recordStats()
                .build();
        bindMetrics(meterRegistry);
    }

    /**
     * Throws {@code LOGIN_RATE_LIMITED} (HTTP 429) when the username or IP is currently locked and
     * enforcement is on. In log-only mode it only logs.
     */
    public void assertNotLocked(String username, String ip) {
        if (!enabled) {
            return;
        }
        Instant now = clock.instant();
        boolean locked = isLocked(usernameKey(username), now) || isLocked(ipKey(ip), now);
        if (!locked) {
            return;
        }
        log.warn("Login rate limit triggered | user={} ip={} enforce={}", username, ip, enforce);
        if (enforce) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "LOGIN_RATE_LIMITED",
                    "Too many failed login attempts. Please try again later.");
        }
    }

    /** Records one failed attempt against both the username and the IP. */
    public void recordFailure(String username, String ip) {
        if (!enabled) {
            return;
        }
        Instant now = clock.instant();
        registerFailure(usernameKey(username), now);
        registerFailure(ipKey(ip), now);
    }

    /** Clears counters for a successful authentication. */
    public void reset(String username, String ip) {
        counters.invalidate(usernameKey(username));
        counters.invalidate(ipKey(ip));
    }

    /** Test/ops helper: drop all tracked state. */
    public void clearAll() {
        counters.invalidateAll();
        counters.cleanUp();
    }

    /** Current physical entry count after applying pending expiry/eviction maintenance. */
    public long trackedKeyCount() {
        counters.cleanUp();
        return counters.estimatedSize();
    }

    /** Whether the given username is currently locked (used by tests/diagnostics). */
    public boolean isUsernameLocked(String username) {
        return isLocked(usernameKey(username), clock.instant());
    }

    private boolean isLocked(String key, Instant now) {
        Counter counter = counters.getIfPresent(key);
        return counter != null && counter.lockedUntil != null && now.isBefore(counter.lockedUntil);
    }

    private void registerFailure(String key, Instant now) {
        counters.asMap().compute(key, (ignored, existing) -> {
            Counter counter = (existing == null) ? new Counter() : existing;
            boolean currentlyLocked = counter.lockedUntil != null && now.isBefore(counter.lockedUntil);
            if (!currentlyLocked) {
                boolean windowExpired = counter.windowStart == null || now.isAfter(counter.windowStart.plus(window));
                if (windowExpired) {
                    counter.windowStart = now;
                    counter.failures = 0;
                    counter.lockedUntil = null;
                }
                counter.failures++;
                if (counter.failures >= maxAttempts) {
                    counter.lockedUntil = now.plus(lockout);
                }
            }
            return counter;
        });
    }

    private String usernameKey(String username) {
        return "u:" + bounded(username == null ? "" : username.trim().toLowerCase(Locale.ROOT));
    }

    private String ipKey(String ip) {
        return "ip:" + bounded(canonicalIp(ip));
    }

    private String canonicalIp(String ip) {
        String normalized = ip == null ? "" : ip.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        boolean numericAddress = normalized.contains(":")
                || normalized.matches("\\d{1,3}(\\.\\d{1,3}){3}");
        if (!normalized.isBlank() && numericAddress) {
            try {
                return InetAddress.getByName(normalized).getHostAddress();
            } catch (Exception ignored) {
                // Preserve the bounded textual value when it is not a valid numeric address.
            }
        }
        return normalized;
    }

    private String bounded(String value) {
        return value.length() <= MAX_KEY_COMPONENT_LENGTH
                ? value
                : value.substring(0, MAX_KEY_COMPONENT_LENGTH);
    }

    private void bindMetrics(MeterRegistry meterRegistry) {
        if (meterRegistry == null) {
            return;
        }
        Gauge.builder("vls.security.login.rate.limit.keys", counters, Cache::estimatedSize)
                .description("Login rate-limit username and IP keys retained in memory")
                .register(meterRegistry);
        FunctionCounter.builder("vls.security.login.rate.limit.evictions", counters,
                        cache -> cache.stats().evictionCount())
                .description("Login rate-limit keys evicted by the bounded cache")
                .register(meterRegistry);
    }

    private static Duration maxDuration(Duration first, Duration second) {
        return first.compareTo(second) >= 0 ? first : second;
    }

    private static Duration normalizeRetention(Duration retention) {
        if (retention == null || retention.isZero() || retention.isNegative()) {
            return Duration.ofMinutes(16);
        }
        return retention;
    }

    private static final class Counter {
        private int failures;
        private Instant windowStart;
        private Instant lockedUntil;
    }
}
