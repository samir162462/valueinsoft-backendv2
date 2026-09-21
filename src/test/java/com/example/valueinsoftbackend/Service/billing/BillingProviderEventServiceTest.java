package com.example.valueinsoftbackend.Service.billing;

import com.example.valueinsoftbackend.DatabaseRequests.DbBillingWriteModels;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * This is the replay guard on the payment webhooks.
 *
 * `isProcessedEvent` decides whether an inbound provider callback has already been handled.
 * Get it wrong in one direction and a duplicate delivery is processed twice — the customer
 * is credited twice for one payment. Get it wrong in the other and a genuine retry after a
 * transient failure is skipped forever, so a payment the customer made is never applied.
 *
 * Providers retry aggressively and deliver out of order, so both directions happen in
 * practice rather than in theory.
 */
class BillingProviderEventServiceTest {

    private static final String PROVIDER = "paymob";
    private static final String EVENT_ID = "evt-9001";

    private DbBillingWriteModels dbBillingWriteModels;
    private BillingProviderEventService service;

    @BeforeEach
    void setUp() {
        dbBillingWriteModels = mock(DbBillingWriteModels.class);
        service = new BillingProviderEventService(dbBillingWriteModels);
    }

    private record Recorded(String processingStatus, String errorMessage) {
    }

    private Recorded recorded() {
        ArgumentCaptor<String> status = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> error = ArgumentCaptor.forClass(String.class);
        verify(dbBillingWriteModels).upsertProviderEvent(
                anyString(), anyString(), anyString(), anyString(), anyString(),
                status.capture(), error.capture());
        return new Recorded(status.getValue(), error.getValue());
    }

    // ── Recording ─────────────────────────────────────────────────────────────────────

    @Test
    void recordsASuccessfulEventAsProcessedWithNoError() {
        service.recordProcessedEvent(PROVIDER, EVENT_ID, "TRANSACTION", "ORDER-1", "{}");

        Recorded event = recorded();
        assertEquals("processed", event.processingStatus());
        // A processed event carrying a stale error message would make triage misleading.
        assertNull(event.errorMessage());
    }

    @Test
    void recordsAFailedEventWithItsErrorMessage() {
        service.recordFailedEvent(PROVIDER, EVENT_ID, "TRANSACTION", "ORDER-1", "{}",
                "Signature verification failed");

        Recorded event = recorded();
        assertEquals("failed", event.processingStatus());
        assertEquals("Signature verification failed", event.errorMessage());
    }

    @Test
    void passesTheProviderAndEventIdentityThrough() {
        service.recordProcessedEvent(PROVIDER, EVENT_ID, "TRANSACTION", "ORDER-1", "{\"a\":1}");

        verify(dbBillingWriteModels).upsertProviderEvent(
                eq(PROVIDER), eq(EVENT_ID), eq("TRANSACTION"), eq("ORDER-1"), eq("{\"a\":1}"),
                eq("processed"), isNull());
    }

    // ── The replay guard ──────────────────────────────────────────────────────────────

    @Test
    void treatsAProcessedEventAsAlreadyHandled() {
        when(dbBillingWriteModels.findProviderEventStatus(PROVIDER, EVENT_ID)).thenReturn("processed");
        assertTrue(service.isProcessedEvent(PROVIDER, EVENT_ID));
    }

    @Test
    void ignoresCasingOnTheStoredStatus() {
        when(dbBillingWriteModels.findProviderEventStatus(PROVIDER, EVENT_ID)).thenReturn("PROCESSED");
        assertTrue(service.isProcessedEvent(PROVIDER, EVENT_ID));
    }

    @Test
    void treatsAnUnknownEventAsNotYetHandled() {
        // No row: the lookup returns null. The comparison is written literal-first
        // (`"processed".equalsIgnoreCase(value)`) precisely so this is false rather than a
        // NullPointerException — reversing the operands would throw on every first delivery.
        when(dbBillingWriteModels.findProviderEventStatus(PROVIDER, EVENT_ID)).thenReturn(null);
        assertFalse(service.isProcessedEvent(PROVIDER, EVENT_ID));
    }

    @Test
    void treatsAFailedEventAsStillNeedingWork() {
        // A retry after a transient failure has to be allowed through, or a payment the
        // customer made is never applied.
        when(dbBillingWriteModels.findProviderEventStatus(PROVIDER, EVENT_ID)).thenReturn("failed");
        assertFalse(service.isProcessedEvent(PROVIDER, EVENT_ID));
    }

    @Test
    void treatsAnyOtherStatusAsNotProcessed() {
        when(dbBillingWriteModels.findProviderEventStatus(PROVIDER, EVENT_ID)).thenReturn("pending");
        assertFalse(service.isProcessedEvent(PROVIDER, EVENT_ID));
    }

    @Test
    void looksUpTheEventItWasAskedAbout() {
        when(dbBillingWriteModels.findProviderEventStatus(anyString(), anyString())).thenReturn("processed");

        service.isProcessedEvent(PROVIDER, EVENT_ID);

        verify(dbBillingWriteModels).findProviderEventStatus(PROVIDER, EVENT_ID);
    }
}
