package com.example.valueinsoftbackend.Service.billing;

import com.example.valueinsoftbackend.DatabaseRequests.DbBillingWriteModels;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * This service is the audit trail for a branch's subscription lifecycle: every state change
 * a customer is billed for lands here as an event with a from-state and a to-state.
 *
 * Two things are worth pinning. The transitions themselves, because a wrong from/to pair
 * corrupts the history silently and nothing downstream would notice. And that the metadata
 * is valid JSON, because the column is JSONB — malformed content is not stored badly, it is
 * rejected outright, and the moment that happens is during settlement of a payment the
 * customer has already made.
 */
class BillingEntitlementServiceTest {

    private static final int BRANCH_ID = 7;

    private final ObjectMapper mapper = new ObjectMapper();

    private DbBillingWriteModels dbBillingWriteModels;
    private BillingEntitlementService service;

    @BeforeEach
    void setUp() {
        dbBillingWriteModels = mock(DbBillingWriteModels.class);
        service = new BillingEntitlementService(dbBillingWriteModels);
    }

    private record Event(String eventType, String fromState, String toState,
                         String reasonCode, String metadataJson) {
    }

    private Event captured() {
        ArgumentCaptor<String> eventType = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> fromState = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> toState = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> reasonCode = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> metadataJson = ArgumentCaptor.forClass(String.class);

        verify(dbBillingWriteModels).createEntitlementEvent(
                org.mockito.ArgumentMatchers.anyInt(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                eventType.capture(),
                fromState.capture(),
                toState.capture(),
                reasonCode.capture(),
                metadataJson.capture());

        return new Event(eventType.getValue(), fromState.getValue(), toState.getValue(),
                reasonCode.getValue(), metadataJson.getValue());
    }

    private JsonNode metadata() {
        return assertDoesNotThrow(() -> mapper.readTree(captured().metadataJson()));
    }

    // ── Lifecycle transitions ─────────────────────────────────────────────────────────

    @Test
    void aNewSubscriptionEntersPendingPaymentFromNoPriorState() {
        service.recordPendingPayment(BRANCH_ID, 100L, 200L);

        Event event = captured();
        assertEquals("subscription_pending_payment", event.eventType());
        // No prior state: the subscription did not exist before this event.
        assertNull(event.fromState());
        assertEquals("pending_payment", event.toState());
        assertEquals("branch_subscription_created", event.reasonCode());
    }

    @Test
    void aPaidSubscriptionMovesFromPendingPaymentToActive() {
        service.recordActivated(BRANCH_ID, "ORDER-9001");

        Event event = captured();
        assertEquals("subscription_paid", event.eventType());
        assertEquals("pending_payment", event.fromState());
        assertEquals("active", event.toState());
        assertEquals("provider_payment_success", event.reasonCode());
    }

    @Test
    void aRenewalMovesBackFromActiveToPendingPayment() {
        service.recordPendingRenewal(BRANCH_ID, 101L, 201L, 100L);

        Event event = captured();
        assertEquals("subscription_renewal_pending_payment", event.eventType());
        assertEquals("active", event.fromState());
        assertEquals("pending_payment", event.toState());
    }

    @Test
    void anUnpaidRenewalMovesFromPendingPaymentToPastDue() {
        service.recordPastDue(BRANCH_ID, 101L, 201L, 3);

        Event event = captured();
        assertEquals("subscription_past_due", event.eventType());
        assertEquals("pending_payment", event.fromState());
        assertEquals("past_due", event.toState());
        // The dunning attempt is part of the reason, so the audit trail shows which retry
        // gave up rather than just that one did.
        assertEquals("dunning_attempt_3", event.reasonCode());
    }

    @Test
    void aManualAdjustmentRecordsTheStatesTheOperatorChose() {
        service.recordManualStateChange(BRANCH_ID, 101L, 201L, "past_due", "active",
                "support_goodwill_credit", "{\"ticket\":\"SUP-42\"}");

        Event event = captured();
        assertEquals("subscription_manual_billing_adjustment", event.eventType());
        assertEquals("past_due", event.fromState());
        assertEquals("active", event.toState());
        assertEquals("support_goodwill_credit", event.reasonCode());
    }

    // ── Metadata must be valid JSON, because the column is JSONB ──────────────────────

    @Test
    void recordsTheSubscriptionAndInvoiceIdsAsNumbers() {
        service.recordPendingPayment(BRANCH_ID, 100L, 200L);

        JsonNode metadata = metadata();
        assertEquals(100L, metadata.get("branchSubscriptionId").asLong());
        assertEquals(200L, metadata.get("billingInvoiceId").asLong());
    }

    @Test
    void recordsTheDunningAttemptNumber() {
        service.recordPastDue(BRANCH_ID, 101L, 201L, 3);
        assertEquals(3, metadata().get("attemptNumber").asInt());
    }

    @Test
    void recordsThePreviousSubscriptionOnRenewal() {
        service.recordPendingRenewal(BRANCH_ID, 101L, 201L, 100L);
        assertEquals(100L, metadata().get("previousBranchSubscriptionId").asLong());
    }

    @Test
    void recordsAPlainExternalOrderId() {
        service.recordActivated(BRANCH_ID, "ORDER-9001");
        assertEquals("ORDER-9001", metadata().get("externalOrderId").asText());
    }

    @Test
    void escapesQuotesInAProviderSuppliedOrderId() {
        // Regression: this used to be built by string concatenation, so a quote produced
        // malformed JSON and the JSONB insert failed — during settlement of a payment the
        // customer had already made.
        service.recordActivated(BRANCH_ID, "ORDER\"9001");
        assertEquals("ORDER\"9001", metadata().get("externalOrderId").asText());
    }

    @Test
    void escapesBackslashesInAProviderSuppliedOrderId() {
        service.recordActivated(BRANCH_ID, "ORDER\\9001");
        assertEquals("ORDER\\9001", metadata().get("externalOrderId").asText());
    }

    @Test
    void survivesANullOrderId() {
        service.recordActivated(BRANCH_ID, null);
        // Null must serialize as a JSON null, not the four characters n-u-l-l unquoted in a
        // string position.
        assertTrue(metadata().get("externalOrderId").isNull());
    }
}
