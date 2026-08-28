package com.example.valueinsoftbackend.notification.stream;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import org.springframework.http.HttpStatus;

public final class NotificationTicketRateLimitedException extends ApiException {
    private final long retryAfterSeconds;

    public NotificationTicketRateLimitedException(long retryAfterSeconds) {
        super(HttpStatus.TOO_MANY_REQUESTS,
                "NOTIFICATION_TICKET_RATE_LIMITED",
                "Too many notification reconnect attempts; try again shortly");
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
