package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Billing.BillingBalanceCreditRequest;
import com.example.valueinsoftbackend.Model.Billing.BillingBalanceCreditResponse;
import com.example.valueinsoftbackend.Service.billing.BillingBalanceService;
import com.example.valueinsoftbackend.Service.platform.PlatformAuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.security.Principal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Platform-admin access to any company's billing balance — cross-tenant by design, so the
 * capability check is the only thing standing between an operator and every customer's money.
 *
 * The property most worth holding still is the *separation* of those capabilities. Reads use
 * `platform.billing.read`; credits and reversals use `platform.billing.balance.write`. If a
 * write endpoint were ever changed to the read capability, everyone who could look at
 * balances could mint credit — and nothing would fail, because the endpoint would keep
 * working perfectly for the people who were always allowed to use it.
 *
 * Second: credit and reversal take the same request type and return the same 201. The only
 * thing distinguishing "add money" from "take it back" is which service method is called, so
 * a transposition between the two handlers would compile, type-check and return the expected
 * status while doing the opposite of what was asked.
 */
class BillingCompanyBalanceControllerTest {

    private static final int COMPANY_ID = 1074;
    private static final String READ = "platform.billing.read";
    private static final String WRITE = "platform.billing.balance.write";

    private BillingBalanceService billingBalanceService;
    private PlatformAuthorizationService platformAuthorizationService;
    private BillingCompanyBalanceController controller;

    private final Principal principal = () -> "platform.operator";

    @BeforeEach
    void setUp() {
        billingBalanceService = mock(BillingBalanceService.class);
        platformAuthorizationService = mock(PlatformAuthorizationService.class);
        controller = new BillingCompanyBalanceController(billingBalanceService, platformAuthorizationService);
    }

    private void denyCapability(String capability) {
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "PLATFORM_CAPABILITY_DENIED", "Not permitted"))
                .when(platformAuthorizationService)
                .requirePlatformCapability("platform.operator", capability);
    }

    // ── Capability separation ─────────────────────────────────────────────────────────

    @Test
    void readingABalanceRequiresOnlyTheReadCapability() {
        controller.getBalance(principal, COMPANY_ID, "EGP");
        verify(platformAuthorizationService).requirePlatformCapability("platform.operator", READ);
    }

    @Test
    void readingTheLedgerRequiresOnlyTheReadCapability() {
        controller.getLedger(principal, COMPANY_ID, "EGP", "credit", 1, 20);
        verify(platformAuthorizationService).requirePlatformCapability("platform.operator", READ);
    }

    @Test
    void creditingABalanceRequiresTheWriteCapability() {
        controller.creditBalance(principal, COMPANY_ID, request());

        verify(platformAuthorizationService).requirePlatformCapability("platform.operator", WRITE);
        // Explicitly *not* the read capability: minting credit must demand more than viewing.
        verify(platformAuthorizationService, never()).requirePlatformCapability("platform.operator", READ);
    }

    @Test
    void reversingABalanceRequiresTheWriteCapability() {
        controller.reverseBalance(principal, COMPANY_ID, request());

        verify(platformAuthorizationService).requirePlatformCapability("platform.operator", WRITE);
        verify(platformAuthorizationService, never()).requirePlatformCapability("platform.operator", READ);
    }

    // ── Authorization precedes the work ───────────────────────────────────────────────

    @Test
    void deniedReadsNeverReachTheService() {
        denyCapability(READ);

        assertThrows(ApiException.class, () -> controller.getBalance(principal, COMPANY_ID, "EGP"));

        verify(billingBalanceService, never()).getBalance(anyInt(), anyString());
    }

    @Test
    void deniedCreditsNeverReachTheService() {
        denyCapability(WRITE);

        assertThrows(ApiException.class, () -> controller.creditBalance(principal, COMPANY_ID, request()));

        verify(billingBalanceService, never()).creditBalance(anyInt(), any(), anyString());
    }

    @Test
    void deniedReversalsNeverReachTheService() {
        denyCapability(WRITE);

        assertThrows(ApiException.class, () -> controller.reverseBalance(principal, COMPANY_ID, request()));

        verify(billingBalanceService, never()).reverseBalance(anyInt(), any(), anyString());
    }

    // ── Credit and reversal are not interchangeable ───────────────────────────────────

    @Test
    void creditDispatchesToCreditOnly() {
        BillingBalanceCreditRequest request = request();

        controller.creditBalance(principal, COMPANY_ID, request);

        verify(billingBalanceService).creditBalance(COMPANY_ID, request, "platform.operator");
        verify(billingBalanceService, never()).reverseBalance(anyInt(), any(), anyString());
    }

    @Test
    void reversalDispatchesToReversalOnly() {
        BillingBalanceCreditRequest request = request();

        controller.reverseBalance(principal, COMPANY_ID, request);

        verify(billingBalanceService).reverseBalance(COMPANY_ID, request, "platform.operator");
        verify(billingBalanceService, never()).creditBalance(anyInt(), any(), anyString());
    }

    // ── Response shape ────────────────────────────────────────────────────────────────

    @Test
    void creditReturnsCreated() {
        when(billingBalanceService.creditBalance(anyInt(), any(), anyString()))
                .thenReturn(mock(BillingBalanceCreditResponse.class));

        assertEquals(HttpStatus.CREATED,
                controller.creditBalance(principal, COMPANY_ID, request()).getStatusCode());
    }

    @Test
    void reversalReturnsCreated() {
        when(billingBalanceService.reverseBalance(anyInt(), any(), anyString()))
                .thenReturn(mock(BillingBalanceCreditResponse.class));

        assertEquals(HttpStatus.CREATED,
                controller.reverseBalance(principal, COMPANY_ID, request()).getStatusCode());
    }

    // ── Delegation ────────────────────────────────────────────────────────────────────

    @Test
    void passesTheLedgerFiltersAndPagingThrough() {
        controller.getLedger(principal, COMPANY_ID, "USD", "reversal", 3, 50);
        verify(billingBalanceService).getLedger(COMPANY_ID, "USD", "reversal", 3, 50);
    }

    @Test
    void allowsAnAbsentCurrencyOnReads() {
        // currencyCode is optional; the service decides the default rather than the endpoint.
        controller.getBalance(principal, COMPANY_ID, null);
        verify(billingBalanceService).getBalance(COMPANY_ID, null);
    }

    @Test
    void attributesTheWriteToTheAuthenticatedOperator() {
        controller.creditBalance(principal, COMPANY_ID, request());

        // A manual balance adjustment has to be traceable to a person.
        verify(billingBalanceService).creditBalance(anyInt(), any(), eq("platform.operator"));
    }

    private BillingBalanceCreditRequest request() {
        return mock(BillingBalanceCreditRequest.class);
    }
}
