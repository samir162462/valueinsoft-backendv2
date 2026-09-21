package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Model.Billing.BillingInstaPayAdminModels.DecisionRequest;
import com.example.valueinsoftbackend.Model.Billing.BillingInstaPayAdminModels.DecisionResponse;
import com.example.valueinsoftbackend.Model.Billing.BillingInstaPayAdminModels.ProofUrlResponse;
import com.example.valueinsoftbackend.Model.Billing.BillingInstaPayAdminModels.ReviewPageResponse;
import com.example.valueinsoftbackend.Service.billing.BillingInstaPayReconciliationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.security.Principal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Platform-admin review of customer bank-transfer receipts — approving one credits a
 * company's balance, so the decision endpoint moves money.
 *
 * **Where the guard lives.** This controller performs no authorization itself. The
 * `@EndpointOwnership` annotations name a capability per endpoint, but nothing reads them at
 * runtime — they are metadata, checked only by `EndpointInventoryContractTest` for presence
 * and consistency. Actual enforcement is inside the service's `*ForAuthenticatedUser`
 * methods, which is why every handler takes a `Principal` and passes the name straight
 * through.
 *
 * So the only thing this controller can get wrong is *losing the caller's identity* — and if
 * it did, the service would authorize the wrong principal rather than fail. That is what
 * these tests hold still. Capability enforcement itself belongs to
 * `BillingInstaPayReconciliationServiceTest`, and is deliberately not duplicated here.
 */
class PlatformAdminInstaPayControllerTest {

    private static final long RECEIPT_ID = 9001L;

    private BillingInstaPayReconciliationService reconciliationService;
    private PlatformAdminInstaPayController controller;

    private final Principal principal = () -> "platform.operator";

    @BeforeEach
    void setUp() {
        reconciliationService = mock(BillingInstaPayReconciliationService.class);
        controller = new PlatformAdminInstaPayController(reconciliationService);
    }

    @Test
    void listingPassesTheCallerAndEveryFilterThrough() {
        controller.findReceipts(principal, "PENDING_REVIEW", 1074, 2, 50);

        verify(reconciliationService).findForAuthenticatedUser(
                "platform.operator", "PENDING_REVIEW", 1074, 2, 50);
    }

    @Test
    void listingAllowsTheOptionalFiltersToBeAbsent() {
        controller.findReceipts(principal, null, null, 1, 20);

        // Status and tenant are optional; the service normalizes them rather than the
        // endpoint rejecting a bare listing.
        verify(reconciliationService).findForAuthenticatedUser(
                "platform.operator", null, null, 1, 20);
    }

    @Test
    void listingReturnsTheServicePageUnchanged() {
        ReviewPageResponse expected = new ReviewPageResponse(List.of(), 1, 20, 0L, 0);
        when(reconciliationService.findForAuthenticatedUser(anyString(), any(), any(), anyInt(), anyInt()))
                .thenReturn(expected);

        assertSame(expected, controller.findReceipts(principal, null, null, 1, 20));
    }

    @Test
    void proofUrlPassesTheCallerAndReceiptThrough() {
        controller.getProofUrl(principal, RECEIPT_ID);

        // The proof is a presigned link to a customer's bank receipt, so the identity behind
        // the request has to reach the service that decides whether to mint one.
        verify(reconciliationService).proofUrlForAuthenticatedUser("platform.operator", RECEIPT_ID);
    }

    @Test
    void proofUrlReturnsTheServiceResponseUnchanged() {
        ProofUrlResponse expected = new ProofUrlResponse(RECEIPT_ID, "https://example.test/proof");
        when(reconciliationService.proofUrlForAuthenticatedUser(anyString(), anyLong()))
                .thenReturn(expected);

        assertSame(expected, controller.getProofUrl(principal, RECEIPT_ID));
    }

    @Test
    void decisionPassesTheCallerReceiptAndRequestThrough() {
        DecisionRequest request = new DecisionRequest(
                "APPROVE", new BigDecimal("250.00"), "BANK-REF-1", "Matched statement line");

        controller.decide(principal, RECEIPT_ID, request);

        verify(reconciliationService).decideForAuthenticatedUser(
                "platform.operator", RECEIPT_ID, request);
    }

    @Test
    void decisionReturnsTheServiceResponseUnchanged() {
        DecisionResponse expected = decisionResponse();
        when(reconciliationService.decideForAuthenticatedUser(anyString(), anyLong(), any()))
                .thenReturn(expected);

        assertSame(expected, controller.decide(principal, RECEIPT_ID, decisionRequest()));
    }

    @Test
    void decisionForwardsANullBodyForTheServiceToReject() {
        // The body is not annotated @Valid or required here, so a null reaches the service —
        // which raises BILLING_INSTAPAY_DECISION_REQUIRED. Pinned so that responsibility is
        // not quietly moved without the service keeping its guard.
        controller.decide(principal, RECEIPT_ID, null);

        verify(reconciliationService).decideForAuthenticatedUser("platform.operator", RECEIPT_ID, null);
    }

    @Test
    void aDeniedDecisionPropagatesRatherThanBeingSwallowed() {
        when(reconciliationService.decideForAuthenticatedUser(anyString(), anyLong(), any()))
                .thenThrow(new com.example.valueinsoftbackend.ExceptionPack.ApiException(
                        HttpStatus.FORBIDDEN, "PLATFORM_CAPABILITY_DENIED", "Not permitted"));

        assertThrows(com.example.valueinsoftbackend.ExceptionPack.ApiException.class,
                () -> controller.decide(principal, RECEIPT_ID, decisionRequest()));
    }

    private DecisionRequest decisionRequest() {
        return new DecisionRequest("APPROVE", new BigDecimal("250.00"), "BANK-REF-1", null);
    }

    private DecisionResponse decisionResponse() {
        return new DecisionResponse(
                RECEIPT_ID, 1074, 200L, "APPROVED", new BigDecimal("250.00"), "EGP",
                "BANK-REF-1", 300L, 400L, 500L,
                false, Instant.parse("2026-08-30T10:00:00Z"));
    }
}
