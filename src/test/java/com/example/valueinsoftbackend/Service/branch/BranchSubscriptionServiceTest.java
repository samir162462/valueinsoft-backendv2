package com.example.valueinsoftbackend.Service.branch;

import com.example.valueinsoftbackend.DatabaseRequests.DbBillingWriteModels;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The step that turns a paid invoice into an active subscription.
 *
 * The status string is shared vocabulary: `BillingEntitlementService` records transitions
 * between `pending_payment`, `active` and `past_due`, and this is the write that actually
 * moves the row. If the two ever disagreed on the spelling, the entitlement audit trail
 * would claim a state the subscription table never entered.
 */
class BranchSubscriptionServiceTest {

    private static final String PROVIDER = "paymob";
    private static final String EXTERNAL_ORDER_ID = "ORDER-9001";

    private final ObjectMapper mapper = new ObjectMapper();

    private DbBillingWriteModels dbBillingWriteModels;
    private BranchSubscriptionService service;

    @BeforeEach
    void setUp() {
        dbBillingWriteModels = mock(DbBillingWriteModels.class);
        service = new BranchSubscriptionService(dbBillingWriteModels);
        when(dbBillingWriteModels.updateBranchSubscriptionStatusByExternalOrderId(
                anyString(), anyString(), anyString(), anyString())).thenReturn(1);
    }

    private String capturedMetadata() {
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(dbBillingWriteModels).updateBranchSubscriptionStatusByExternalOrderId(
                anyString(), anyString(), anyString(), captor.capture());
        return captor.getValue();
    }

    @Test
    void activatesTheSubscriptionForThePaidOrder() {
        service.markPaidByExternalOrderId(PROVIDER, EXTERNAL_ORDER_ID);

        verify(dbBillingWriteModels).updateBranchSubscriptionStatusByExternalOrderId(
                eq(PROVIDER), eq(EXTERNAL_ORDER_ID), eq("active"), anyString());
    }

    @Test
    void usesTheSameActiveSpellingAsTheEntitlementAuditTrail() {
        service.markPaidByExternalOrderId(PROVIDER, EXTERNAL_ORDER_ID);

        ArgumentCaptor<String> status = ArgumentCaptor.forClass(String.class);
        verify(dbBillingWriteModels).updateBranchSubscriptionStatusByExternalOrderId(
                anyString(), anyString(), status.capture(), anyString());
        // BillingEntitlementService.recordActivated writes to_state = "active".
        assertEquals("active", status.getValue());
    }

    @Test
    void writesValidJsonForTheJsonbColumn() {
        service.markPaidByExternalOrderId(PROVIDER, EXTERNAL_ORDER_ID);

        // metadata_json is JSONB, so malformed content is rejected rather than stored. This
        // payload is a constant literal — unlike the entitlement events, nothing
        // caller-supplied is interpolated into it — but the column contract is the same.
        JsonNode metadata = assertDoesNotThrow(() -> mapper.readTree(capturedMetadata()));
        assertEquals("provider_payment", metadata.get("source").asText());
        assertEquals("active", metadata.get("status").asText());
    }

    @Test
    void doesNotFailWhenNoSubscriptionMatchesTheOrder() {
        // The UPDATE returns a row count that this method discards, so an external order id
        // matching nothing is indistinguishable from a successful activation. That is
        // survivable for webhook processing — an unmatched event should not poison the queue
        // — but it does mean a subscription that failed to activate raises nothing here. See
        // the open question in BACKEND_TEST_COVERAGE_PLAN.md.
        when(dbBillingWriteModels.updateBranchSubscriptionStatusByExternalOrderId(
                anyString(), anyString(), anyString(), anyString())).thenReturn(0);

        assertDoesNotThrow(() -> service.markPaidByExternalOrderId(PROVIDER, "ORDER-UNKNOWN"));
    }
}
