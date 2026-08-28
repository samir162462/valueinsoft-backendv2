package com.example.valueinsoftbackend.ExceptionPack;

import com.example.valueinsoftbackend.notification.stream.NotificationTicketRateLimitedException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NotificationTicketRateLimitHandlerTest {

    @Test
    void responseIncludesRetryAfterAndExistingApiErrorShape() {
        MockHttpServletRequest request = new MockHttpServletRequest(
                "POST", "/api/v1/notifications/stream/ticket");

        var response = new GlobalExceptionHandler().handleNotificationTicketRateLimited(
                new NotificationTicketRateLimitedException(300), request);

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, response.getStatusCode());
        assertEquals("300", response.getHeaders().getFirst("Retry-After"));
        assertEquals("NOTIFICATION_TICKET_RATE_LIMITED", response.getBody().getCode());
        assertEquals("/api/v1/notifications/stream/ticket", response.getBody().getPath());
    }
}
