package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Config.BillingProperties;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Billing.BillingInvoicePaymentContext;
import com.example.valueinsoftbackend.Model.Billing.BillingPaymentAttemptSnapshot;
import com.example.valueinsoftbackend.Model.Billing.BillingPaymentInitiationRequest;
import com.example.valueinsoftbackend.Model.Billing.BillingPaymentInitiationResponse;
import com.example.valueinsoftbackend.Model.Billing.BillingPaymentPreviewResponse;
import com.example.valueinsoftbackend.Service.billing.BillingInvoicePaymentService;
import com.example.valueinsoftbackend.Service.billing.BillingPaymentInitiationCheckoutHydrator;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.security.Principal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Four endpoints onto a single billing invoice's payment.
 *
 * <p>Unlike the other billing controllers in this package, authorization genuinely lives in this
 * controller — {@code assertCapability} is a private method here, not a service concern — so these
 * tests do assert capabilities rather than deferring to the service. See the
 * {@code @EndpointOwnership} architectural note in BACKEND_TEST_COVERAGE_PLAN.md for why that
 * distinction decides where the assertion belongs.
 *
 * <p>Two risks shape the rest. The read and write endpoints differ by one capability string, and a
 * write endpoint silently downgraded to {@code company.settings.read} would let anyone who can
 * view an invoice spend the company's stored balance settling it. And both service methods the
 * write endpoints call have a two-argument overload that hardcodes the actor to the literal
 * {@code "System"} — dropping the third argument compiles, keeps working, and quietly reassigns
 * every payment in the audit trail to System — so both calls are verified with the principal in
 * position.
 *
 * <p>All response types here are plain {@code @Data} holders, so the fixtures build real instances
 * rather than mocks, per the stubbing lesson recorded in §0 of the plan.
 */
class BillingInvoicePaymentControllerTest {

    private static final long INVOICE_ID = 90210L;
    private static final int COMPANY_ID = 1074;
    private static final int BRANCH_ID = 1095;
    private static final String CALLER = "company.owner";

    private BillingInvoicePaymentService billingInvoicePaymentService;
    private BillingPaymentInitiationCheckoutHydrator checkoutHydrator;
    private AuthorizationService authorizationService;
    private BillingProperties billingProperties;
    private BillingInvoicePaymentController controller;

    private final Principal principal = () -> CALLER;

    @BeforeEach
    void setUp() {
        billingInvoicePaymentService = mock(BillingInvoicePaymentService.class);
        checkoutHydrator = mock(BillingPaymentInitiationCheckoutHydrator.class);
        authorizationService = mock(AuthorizationService.class);

        // A real instance rather than a mock: BillingProperties is a plain configuration holder,
        // and a bare mock would report the rollout flag as false and disable every endpoint here.
        billingProperties = new BillingProperties();
        billingProperties.setBalanceFirstPaymentApisEnabled(true);

        controller = new BillingInvoicePaymentController(
                billingInvoicePaymentService,
                checkoutHydrator,
                authorizationService,
                billingProperties);

        when(billingInvoicePaymentService.requireAuthorizationContext(INVOICE_ID))
                .thenReturn(context());
    }

    // ---------------------------------------------------------------------
    // The rollout kill switch
    // ---------------------------------------------------------------------

    @Test
    void previewIsUnavailableWhileTheBalanceFirstRolloutIsOff() {
        billingProperties.setBalanceFirstPaymentApisEnabled(false);

        assertDisabled(() -> controller.previewPayment(INVOICE_ID, principal));
    }

    @Test
    void initiatingAPaymentIsUnavailableWhileTheRolloutIsOff() {
        billingProperties.setBalanceFirstPaymentApisEnabled(false);

        assertDisabled(() -> controller.initiatePayment(INVOICE_ID, request("idem-1"), principal));
    }

    @Test
    void theLatestAttemptLookupIsUnavailableWhileTheRolloutIsOff() {
        billingProperties.setBalanceFirstPaymentApisEnabled(false);

        assertDisabled(() -> controller.latestPaymentAttempt(INVOICE_ID, principal));
    }

    @Test
    void settlingFromBalanceIsUnavailableWhileTheRolloutIsOff() {
        billingProperties.setBalanceFirstPaymentApisEnabled(false);

        assertDisabled(() -> controller.settleFromBalance(INVOICE_ID, request("idem-1"), principal));
    }

    @Test
    void aDisabledRolloutIsRefusedBeforeTheInvoiceIsEvenLookedUp() {
        // The flag check precedes assertCapability, so a disabled rollout costs no query and
        // discloses nothing about whether the invoice exists.
        billingProperties.setBalanceFirstPaymentApisEnabled(false);

        assertThrows(ApiException.class, () -> controller.previewPayment(INVOICE_ID, principal));

        verify(billingInvoicePaymentService, never()).requireAuthorizationContext(anyLong());
        verify(authorizationService, never()).assertAuthenticatedCapability(
                anyString(), any(), any(), anyString());
    }

    // ---------------------------------------------------------------------
    // Capability separation
    // ---------------------------------------------------------------------

    @Test
    void theTwoReadEndpointsRequireOnlyTheReadCapability() {
        controller.previewPayment(INVOICE_ID, principal);
        controller.latestPaymentAttempt(INVOICE_ID, principal);

        verify(authorizationService, times(2)).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "company.settings.read");
        verify(authorizationService, never()).assertAuthenticatedCapability(
                anyString(), any(), any(), eq("company.settings.edit"));
    }

    @Test
    void initiatingAPaymentRequiresTheEditCapability() {
        stubInitiation();

        controller.initiatePayment(INVOICE_ID, request("idem-1"), principal);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "company.settings.edit");
        verify(authorizationService, never()).assertAuthenticatedCapability(
                anyString(), any(), any(), eq("company.settings.read"));
    }

    @Test
    void settlingFromBalanceRequiresTheEditCapability() {
        // The sharpest case of the pair: this endpoint spends the company's stored balance, so a
        // downgrade to the read capability would let any invoice viewer settle invoices with it.
        stubSettlement();

        controller.settleFromBalance(INVOICE_ID, request("idem-1"), principal);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "company.settings.edit");
        verify(authorizationService, never()).assertAuthenticatedCapability(
                anyString(), any(), any(), eq("company.settings.read"));
    }

    @Test
    void aDeniedCapabilityStopsTheRequestBeforeTheServiceIsCalled() {
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "denied"))
                .when(authorizationService).assertAuthenticatedCapability(
                        CALLER, COMPANY_ID, BRANCH_ID, "company.settings.edit");

        assertEquals("CAPABILITY_DENIED", assertThrows(ApiException.class, () ->
                controller.settleFromBalance(INVOICE_ID, request("idem-1"), principal)).getCode());

        verify(billingInvoicePaymentService, never()).settleFromBalance(anyLong(), any(), anyString());
    }

    @Test
    void theTenantScopeIsTakenFromTheInvoiceRatherThanFromTheCaller() {
        // No endpoint accepts a company or branch id — both are read off the invoice's own payment
        // context, so there is no pairing for a caller to mismatch. That is a stronger position
        // than validating one (compare the duplicated branch-scope guards noted in the plan), and
        // this pins that the authorization call uses the context's ids verbatim.
        BillingInvoicePaymentContext otherTenant = context();
        otherTenant.setCompanyId(2048);
        otherTenant.setBranchId(4096);
        when(billingInvoicePaymentService.requireAuthorizationContext(INVOICE_ID)).thenReturn(otherTenant);

        controller.previewPayment(INVOICE_ID, principal);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, 2048, 4096, "company.settings.read");
    }

    @Test
    void aCompanyWideInvoiceAuthorizesWithANullBranch() {
        BillingInvoicePaymentContext companyWide = context();
        companyWide.setBranchId(null);
        when(billingInvoicePaymentService.requireAuthorizationContext(INVOICE_ID)).thenReturn(companyWide);

        controller.previewPayment(INVOICE_ID, principal);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, null, "company.settings.read");
    }

    @Test
    void authorizationHappensBeforeTheServiceCallNotAfter() {
        InOrder order = inOrder(billingInvoicePaymentService, authorizationService);
        stubInitiation();

        controller.initiatePayment(INVOICE_ID, request("idem-1"), principal);

        order.verify(billingInvoicePaymentService).requireAuthorizationContext(INVOICE_ID);
        order.verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "company.settings.edit");
        order.verify(billingInvoicePaymentService).initiatePayment(eq(INVOICE_ID), any(), eq(CALLER));
    }

    // ---------------------------------------------------------------------
    // Delegation and actor attribution
    // ---------------------------------------------------------------------

    @Test
    void previewReturnsTheServiceResponseUnwrapped() {
        BillingPaymentPreviewResponse preview = new BillingPaymentPreviewResponse();
        when(billingInvoicePaymentService.previewPayment(INVOICE_ID)).thenReturn(preview);

        assertSame(preview, controller.previewPayment(INVOICE_ID, principal));
    }

    @Test
    void initiatingAPaymentAttributesItToTheCallerRatherThanToSystem() {
        // BillingInvoicePaymentService.initiatePayment(long, request) exists and defaults the
        // actor to the literal "System". Losing the third argument here would compile and keep
        // working, while every payment in the audit trail became System's.
        stubInitiation();

        controller.initiatePayment(INVOICE_ID, request("idem-1"), principal);

        verify(billingInvoicePaymentService).initiatePayment(eq(INVOICE_ID), any(), eq(CALLER));
    }

    @Test
    void settlingFromBalanceAttributesItToTheCallerRatherThanToSystem() {
        // Same overload trap, and worse here: the two-argument settleFromBalance also skips
        // requireOperatorReason, so dropping the actor would drop the reason requirement with it.
        stubSettlement();

        controller.settleFromBalance(INVOICE_ID, request("idem-1"), principal);

        verify(billingInvoicePaymentService).settleFromBalance(eq(INVOICE_ID), any(), eq(CALLER));
    }

    @Test
    void theRequestBodyIsForwardedWithoutBeingRebuilt() {
        BillingPaymentInitiationRequest body = request("idem-42");
        stubInitiation();

        controller.initiatePayment(INVOICE_ID, body, principal);

        verify(billingInvoicePaymentService).initiatePayment(INVOICE_ID, body, CALLER);
    }

    @Test
    void anAbsentBodyIsForwardedAsNullForTheServiceToReject() {
        // @RequestBody(required = false) means null is reachable. The controller must not
        // substitute an empty request, because the service's idempotency-key and operator-reason
        // guards are what turn a missing body into a 400 rather than an unkeyed payment attempt.
        stubInitiation();
        stubSettlement();

        controller.initiatePayment(INVOICE_ID, null, principal);
        controller.settleFromBalance(INVOICE_ID, null, principal);

        verify(billingInvoicePaymentService).initiatePayment(INVOICE_ID, null, CALLER);
        verify(billingInvoicePaymentService).settleFromBalance(INVOICE_ID, null, CALLER);
    }

    // ---------------------------------------------------------------------
    // Status codes and the checkout hydrator
    // ---------------------------------------------------------------------

    @Test
    void initiatingAPaymentRespondsWithCreated() {
        stubInitiation();

        ResponseEntity<BillingPaymentInitiationResponse> response =
                controller.initiatePayment(INVOICE_ID, request("idem-1"), principal);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
    }

    @Test
    void initiationRunsThroughTheCheckoutHydratorAndReturnsItsResult() {
        BillingPaymentInitiationResponse raw = new BillingPaymentInitiationResponse();
        BillingPaymentInitiationResponse hydrated = new BillingPaymentInitiationResponse();
        when(billingInvoicePaymentService.initiatePayment(anyLong(), any(), anyString())).thenReturn(raw);
        when(checkoutHydrator.hydrateCheckoutUrl(raw)).thenReturn(hydrated);

        ResponseEntity<BillingPaymentInitiationResponse> response =
                controller.initiatePayment(INVOICE_ID, request("idem-1"), principal);

        assertSame(hydrated, response.getBody());
        verify(checkoutHydrator).hydrateCheckoutUrl(raw);
    }

    @Test
    void settlingFromBalanceDeliberatelySkipsTheCheckoutHydrator() {
        // A balance settlement has no external checkout to redirect to, so there is no URL to
        // hydrate. Adding the hydrator here "for consistency" would attach a checkout link to a
        // payment that was already settled internally.
        BillingPaymentInitiationResponse settled = new BillingPaymentInitiationResponse();
        when(billingInvoicePaymentService.settleFromBalance(anyLong(), any(), anyString()))
                .thenReturn(settled);

        BillingPaymentInitiationResponse response =
                controller.settleFromBalance(INVOICE_ID, request("idem-1"), principal);

        assertSame(settled, response);
        verify(checkoutHydrator, never()).hydrateCheckoutUrl(any());
    }

    @Test
    void theLatestPaymentAttemptIsReturnedWithTwoHundred() {
        BillingPaymentAttemptSnapshot attempt = new BillingPaymentAttemptSnapshot();
        when(billingInvoicePaymentService.latestPaymentAttempt(INVOICE_ID)).thenReturn(attempt);

        ResponseEntity<BillingPaymentAttemptSnapshot> response =
                controller.latestPaymentAttempt(INVOICE_ID, principal);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertSame(attempt, response.getBody());
    }

    @Test
    void anInvoiceWithNoAttemptYetAnswersNoContentRatherThanANullBody() {
        // 204 with an empty body, not 200 with null: the client distinguishes "never attempted"
        // from "attempted, and here is nothing".
        when(billingInvoicePaymentService.latestPaymentAttempt(INVOICE_ID)).thenReturn(null);

        ResponseEntity<BillingPaymentAttemptSnapshot> response =
                controller.latestPaymentAttempt(INVOICE_ID, principal);

        assertEquals(HttpStatus.NO_CONTENT, response.getStatusCode());
        assertNull(response.getBody());
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private void assertDisabled(org.junit.jupiter.api.function.Executable call) {
        ApiException exception = assertThrows(ApiException.class, call);
        assertEquals("BILLING_BALANCE_FIRST_APIS_DISABLED", exception.getCode());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exception.getStatus());
    }

    private BillingInvoicePaymentContext context() {
        BillingInvoicePaymentContext context = new BillingInvoicePaymentContext();
        context.setBillingInvoiceId(INVOICE_ID);
        context.setBillingAccountId(55L);
        context.setCompanyId(COMPANY_ID);
        context.setBranchId(BRANCH_ID);
        context.setInvoiceStatus("OPEN");
        context.setCurrencyCode("EGP");
        return context;
    }

    private BillingPaymentInitiationRequest request(String idempotencyKey) {
        return new BillingPaymentInitiationRequest(idempotencyKey, Boolean.TRUE, "settled by finance");
    }

    private void stubInitiation() {
        BillingPaymentInitiationResponse response = new BillingPaymentInitiationResponse();
        when(billingInvoicePaymentService.initiatePayment(anyLong(), any(), anyString()))
                .thenReturn(response);
        when(checkoutHydrator.hydrateCheckoutUrl(any())).thenReturn(response);
    }

    private void stubSettlement() {
        when(billingInvoicePaymentService.settleFromBalance(anyLong(), any(), anyString()))
                .thenReturn(new BillingPaymentInitiationResponse());
    }
}
