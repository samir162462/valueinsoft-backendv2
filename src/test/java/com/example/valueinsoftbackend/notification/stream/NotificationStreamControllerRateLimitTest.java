package com.example.valueinsoftbackend.notification.stream;

import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.notification.config.NotificationProperties;
import com.example.valueinsoftbackend.notification.control.NotificationControlGate;
import com.example.valueinsoftbackend.notification.service.NotificationRateLimiter;
import com.example.valueinsoftbackend.notification.service.NotificationRequestContextResolver;
import com.example.valueinsoftbackend.notification.service.NotificationSummaryService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import java.security.Principal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NotificationStreamControllerRateLimitTest {

    @Test
    void appliesPerSessionAndAggregateUserLimitsWithoutStoringRawSessionInRedisKey() {
        Fixture fixture = fixture();
        when(fixture.rateLimiter.tryAcquire(anyLong(),
                eq(NotificationRateLimiter.SSE_TICKET_SESSION), any())).thenReturn(true);
        when(fixture.rateLimiter.tryAcquire(anyLong(),
                eq(NotificationRateLimiter.SSE_TICKET_USER), any())).thenReturn(true);
        when(fixture.tickets.issue(any())).thenReturn(new SseTicketService.Ticket("ticket", 30));

        fixture.controller.issueTicket(fixture.principal, "tab-session-secret");

        ArgumentCaptor<String> sessionKey = ArgumentCaptor.forClass(String.class);
        verify(fixture.rateLimiter).tryAcquire(
                eq(42L), eq(NotificationRateLimiter.SSE_TICKET_SESSION), sessionKey.capture());
        assertTrue(sessionKey.getValue().startsWith("7:"));
        assertTrue(!sessionKey.getValue().contains("tab-session-secret"));
        verify(fixture.rateLimiter).tryAcquire(
                eq(42L), eq(NotificationRateLimiter.SSE_TICKET_USER), eq("7"));
    }

    @Test
    void rejectedSessionReturnsFiveMinuteRetryContract() {
        Fixture fixture = fixture();
        when(fixture.rateLimiter.tryAcquire(anyLong(),
                eq(NotificationRateLimiter.SSE_TICKET_SESSION), any())).thenReturn(false);
        when(fixture.rateLimiter.tryAcquire(anyLong(),
                eq(NotificationRateLimiter.SSE_TICKET_USER), any())).thenReturn(true);

        NotificationTicketRateLimitedException exception = assertThrows(
                NotificationTicketRateLimitedException.class,
                () -> fixture.controller.issueTicket(fixture.principal, "tab-1"));

        assertEquals(300L, exception.getRetryAfterSeconds());
        assertEquals("NOTIFICATION_TICKET_RATE_LIMITED", exception.getCode());
    }

    @SuppressWarnings("unchecked")
    private static Fixture fixture() {
        NotificationProperties properties = new NotificationProperties();
        properties.setEnabled(true);
        ObjectProvider<NotificationControlGate> gateProvider = mock(ObjectProvider.class);
        when(gateProvider.getIfAvailable()).thenReturn(null);
        NotificationRequestContextResolver contexts = mock(NotificationRequestContextResolver.class);
        when(contexts.resolve("owner")).thenReturn(
                new NotificationRequestContextResolver.Context(42L, 3, 7, "owner"));
        AuthorizationService authorization = mock(AuthorizationService.class);
        SseTicketService tickets = mock(SseTicketService.class);
        NotificationRateLimiter rateLimiter = mock(NotificationRateLimiter.class);
        NotificationStreamController controller = new NotificationStreamController(
                properties,
                gateProvider,
                contexts,
                authorization,
                tickets,
                mock(SseConnectionRegistry.class),
                mock(FeedChangeReplayService.class),
                mock(NotificationSummaryService.class),
                rateLimiter
        );
        return new Fixture(controller, rateLimiter, tickets, () -> "owner");
    }

    private record Fixture(NotificationStreamController controller,
                           NotificationRateLimiter rateLimiter,
                           SseTicketService tickets,
                           Principal principal) {
    }
}
