package com.example.valueinsoftbackend.notification.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * A Redis listener container whose initial connection failure does not abort the
 * entire application.
 *
 * <p>{@link RedisMessageListenerContainer} already retries failed subscriptions
 * using its configured recovery backoff. Its {@code start()} method also reports
 * the first connection failure to Spring, however, which makes an unavailable
 * Redis instance fatal during application-context startup. Notification delivery
 * is designed to fall back to static controls and polling while Redis is
 * unavailable, so only that initial connection failure is suppressed here. Any
 * other startup error is still propagated.
 */
public class ResilientRedisMessageListenerContainer extends RedisMessageListenerContainer {

    private static final Logger log =
            LoggerFactory.getLogger(ResilientRedisMessageListenerContainer.class);

    private final String purpose;

    public ResilientRedisMessageListenerContainer(String purpose) {
        this.purpose = purpose;
    }

    @Override
    public void start() {
        try {
            super.start();
        } catch (RuntimeException exception) {
            if (!hasConnectionFailure(exception)) {
                throw exception;
            }
            log.warn(
                    "{} Redis subscription is unavailable at startup; "
                            + "continuing in degraded mode while the listener retries: {}",
                    purpose,
                    mostSpecificMessage(exception));
        }
    }

    private static boolean hasConnectionFailure(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof RedisConnectionFailureException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static String mostSpecificMessage(Throwable throwable) {
        Throwable current = throwable;
        Throwable last = throwable;
        while (current != null) {
            last = current;
            current = current.getCause();
        }
        return last.getMessage() == null
                ? last.getClass().getSimpleName()
                : last.getMessage();
    }
}
