package com.example.valueinsoftbackend.Service.finance;

import com.example.valueinsoftbackend.DatabaseRequests.DbFinanceProjection;
import com.example.valueinsoftbackend.DatabaseRequests.DbFinanceSetup;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Finance.FinanceAccountBalanceRebuildResponse;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Rebuilding the account balance projection for one fiscal period and currency.
 *
 * <p>One public method, but it is the operation that reconstructs every account balance from the
 * journal lines, so the tests concentrate on three things a defect here would cost. The reset must
 * happen before the recompute, or the rebuild overwrites itself. The four row counts it reports are
 * adjacent numbers of near-identical type and are the only evidence an operator gets that the
 * rebuild did anything, so they are asserted positionally with distinct values. And the balance
 * verdict — the one check that would notice the projection not balancing — is computed with
 * {@code compareTo} rather than {@code equals}, which is correct for {@code BigDecimal} and easy
 * to "simplify" into a scale-sensitive comparison that reports a balanced ledger as broken.
 */
class FinanceProjectionServiceTest {

    private static final String ACTOR = "amina";
    private static final String PRINCIPAL = ACTOR + " : Accountant";
    private static final int ACTOR_USER_ID = 41;
    private static final int COMPANY_ID = 7;
    private static final UUID FISCAL_PERIOD_ID = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final String CURRENCY = "EGP";

    private DbFinanceProjection dbFinanceProjection;
    private DbFinanceSetup dbFinanceSetup;
    private AuthorizationService authorizationService;
    private FinanceAuditService financeAuditService;
    private FinanceProjectionService service;

    @BeforeEach
    void setUp() {
        dbFinanceProjection = Mockito.mock(DbFinanceProjection.class);
        dbFinanceSetup = Mockito.mock(DbFinanceSetup.class);
        authorizationService = Mockito.mock(AuthorizationService.class);
        financeAuditService = Mockito.mock(FinanceAuditService.class);

        service = new FinanceProjectionService(
                dbFinanceProjection,
                dbFinanceSetup,
                authorizationService,
                financeAuditService);

        when(dbFinanceSetup.companyExists(COMPANY_ID)).thenReturn(true);
        when(dbFinanceSetup.fiscalPeriodExists(COMPANY_ID, FISCAL_PERIOD_ID)).thenReturn(true);
        when(financeAuditService.resolveActorUserId(PRINCIPAL)).thenReturn(ACTOR_USER_ID);
        stubTotals("600.0000", "600.0000");
    }

    // ---------------------------------------------------------------------
    // Guards, and when they run relative to authorization
    // ---------------------------------------------------------------------

    @Test
    void rebuildingRequiresTheFinanceEditCapabilityAtCompanyScope() {
        service.rebuildAccountBalancesForAuthenticatedUser(PRINCIPAL, COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY);

        // Null branch: a projection rebuild spans every branch in the period, so it cannot be
        // authorized against one.
        verify(authorizationService).assertAuthenticatedCapability(
                PRINCIPAL, COMPANY_ID, null, "finance.entry.edit");
    }

    @Test
    void aDeniedCapabilityStopsTheRebuildBeforeAnyRowIsTouched() {
        Mockito.doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "denied"))
                .when(authorizationService).assertAuthenticatedCapability(
                        PRINCIPAL, COMPANY_ID, null, "finance.entry.edit");

        assertEquals("CAPABILITY_DENIED", assertThrows(ApiException.class, () ->
                service.rebuildAccountBalancesForAuthenticatedUser(
                        PRINCIPAL, COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY)).getCode());

        verify(dbFinanceProjection, never()).resetAccountBalancesForPeriod(
                anyInt(), any(), anyString(), nullable(Integer.class));
    }

    @Test
    void aMissingCompanyIsRejected() {
        when(dbFinanceSetup.companyExists(404)).thenReturn(false);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.rebuildAccountBalancesForAuthenticatedUser(PRINCIPAL, 404, FISCAL_PERIOD_ID, CURRENCY));

        assertEquals("FINANCE_COMPANY_NOT_FOUND", exception.getCode());
        assertEquals(HttpStatus.NOT_FOUND, exception.getStatus());
    }

    @Test
    void aFiscalPeriodBelongingToAnotherCompanyIsRejected() {
        UUID foreignPeriod = UUID.fromString("00000000-0000-0000-0000-000000000999");
        when(dbFinanceSetup.fiscalPeriodExists(COMPANY_ID, foreignPeriod)).thenReturn(false);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.rebuildAccountBalancesForAuthenticatedUser(PRINCIPAL, COMPANY_ID, foreignPeriod, CURRENCY));

        assertEquals("FINANCE_FISCAL_PERIOD_INVALID", exception.getCode());
        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
    }

    @Test
    void aNullFiscalPeriodIsRejectedByTheSameGuard() {
        ApiException exception = assertThrows(ApiException.class, () ->
                service.rebuildAccountBalancesForAuthenticatedUser(PRINCIPAL, COMPANY_ID, null, CURRENCY));

        assertEquals("FINANCE_FISCAL_PERIOD_INVALID", exception.getCode());
        // The null check short-circuits the `||`, so fiscalPeriodExists is never reached at all
        // rather than being called with a null period id.
        verify(dbFinanceSetup, never()).fiscalPeriodExists(anyInt(), any());
    }

    @Test
    void aCurrencyCodeThatIsNotThreeUppercaseLettersIsRejected() {
        for (String invalid : new String[]{"egp", "EG", "EGPX", "E G", "", "eGp"}) {
            ApiException exception = assertThrows(ApiException.class, () ->
                    service.rebuildAccountBalancesForAuthenticatedUser(
                            PRINCIPAL, COMPANY_ID, FISCAL_PERIOD_ID, invalid),
                    invalid + " should not be accepted as a currency code");
            assertEquals("FINANCE_CURRENCY_INVALID", exception.getCode());
        }
    }

    @Test
    void aNullCurrencyCodeIsRejected() {
        ApiException exception = assertThrows(ApiException.class, () ->
                service.rebuildAccountBalancesForAuthenticatedUser(PRINCIPAL, COMPANY_ID, FISCAL_PERIOD_ID, null));

        assertEquals("FINANCE_CURRENCY_INVALID", exception.getCode());
    }

    @Test
    void everyValidationIsAnsweredBeforeTheCapabilityCheckRuns() {
        // Recorded, not endorsed. authorizeEdit is the fourth guard, not the first, so a caller
        // with no capability on this company still learns whether the company exists, whether a
        // fiscal period id belongs to it, and whether a currency code is well formed. That is a
        // broader probe than the equivalent ordering noted for FinanceJournalService, and the
        // same argument applies: authorizing first would also save two queries on the denied path.
        when(dbFinanceSetup.companyExists(404)).thenReturn(false);

        assertThrows(ApiException.class, () ->
                service.rebuildAccountBalancesForAuthenticatedUser(PRINCIPAL, 404, FISCAL_PERIOD_ID, CURRENCY));

        verify(authorizationService, never()).assertAuthenticatedCapability(
                anyString(), any(), any(), anyString());
    }

    // ---------------------------------------------------------------------
    // The rebuild itself
    // ---------------------------------------------------------------------

    @Test
    void theProjectionIsResetBeforeItIsRecomputed() {
        // Load-bearing order. The reset zeroes the period figures and restores closing balances to
        // opening; running it after the recompute would erase the rebuild it was meant to prepare
        // for, leaving every account at its opening balance and the period's activity gone.
        InOrder order = inOrder(dbFinanceProjection);

        service.rebuildAccountBalancesForAuthenticatedUser(PRINCIPAL, COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY);

        order.verify(dbFinanceProjection).resetAccountBalancesForPeriod(
                COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY, ACTOR_USER_ID);
        order.verify(dbFinanceProjection).rebuildBranchAccountBalances(
                COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY, ACTOR_USER_ID);
        order.verify(dbFinanceProjection).rebuildCompanyAccountBalances(
                COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY, ACTOR_USER_ID);
    }

    @Test
    void theFourRowCountsReachTheResponseInPosition() {
        // Three ints and a long, adjacent in both the constructor and the audit payload. Distinct
        // values here so a transposition fails instead of type-checking and reporting nonsense to
        // whoever is deciding whether the rebuild worked.
        when(dbFinanceProjection.resetAccountBalancesForPeriod(anyInt(), any(), anyString(), nullable(Integer.class)))
                .thenReturn(11);
        when(dbFinanceProjection.rebuildBranchAccountBalances(anyInt(), any(), anyString(), nullable(Integer.class)))
                .thenReturn(22);
        when(dbFinanceProjection.rebuildCompanyAccountBalances(anyInt(), any(), anyString(), nullable(Integer.class)))
                .thenReturn(33);
        when(dbFinanceProjection.countAccountBalanceRows(COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY))
                .thenReturn(44L);

        FinanceAccountBalanceRebuildResponse response = service.rebuildAccountBalancesForAuthenticatedUser(
                PRINCIPAL, COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY);

        assertEquals(11, response.getResetRowCount());
        assertEquals(22, response.getBranchProjectionRowCount());
        assertEquals(33, response.getCompanyProjectionRowCount());
        assertEquals(44L, response.getTotalProjectionRowCount());
    }

    @Test
    void theResponseEchoesTheRequestedPeriodAndCurrency() {
        FinanceAccountBalanceRebuildResponse response = service.rebuildAccountBalancesForAuthenticatedUser(
                PRINCIPAL, COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY);

        assertEquals(COMPANY_ID, response.getCompanyId());
        assertEquals(FISCAL_PERIOD_ID, response.getFiscalPeriodId());
        assertEquals(CURRENCY, response.getCurrencyCode());
        assertNotNull(response.getRebuiltAt(), "the rebuild must be stamped for the audit trail");
    }

    @Test
    void theSameResolvedActorIsStampedOnAllThreeWrites() {
        service.rebuildAccountBalancesForAuthenticatedUser(PRINCIPAL, COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY);

        verify(dbFinanceProjection).resetAccountBalancesForPeriod(
                COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY, ACTOR_USER_ID);
        verify(dbFinanceProjection).rebuildBranchAccountBalances(
                COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY, ACTOR_USER_ID);
        verify(dbFinanceProjection).rebuildCompanyAccountBalances(
                COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY, ACTOR_USER_ID);
    }

    @Test
    void anUnresolvableActorStillRebuildsAndLeavesTheRowsUnattributed() {
        // Recorded, not endorsed. resolveActorUserId returns null when the principal does not
        // resolve to a user, and that null flows through to created_by/updated_by as SQL NULL.
        // FinanceJournalService faces the same question and fails closed with USER_NOT_FOUND
        // before posting; this path proceeds and produces an unattributed rebuild of every account
        // balance in the period. One of the two behaviours is wrong, and it is worth deciding
        // which — the projection is derived data, so proceeding is defensible, but then the
        // inconsistency should be deliberate.
        when(financeAuditService.resolveActorUserId(PRINCIPAL)).thenReturn(null);

        FinanceAccountBalanceRebuildResponse response = service.rebuildAccountBalancesForAuthenticatedUser(
                PRINCIPAL, COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY);

        assertNotNull(response);
        verify(dbFinanceProjection).resetAccountBalancesForPeriod(
                COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY, null);
        verify(dbFinanceProjection).rebuildBranchAccountBalances(
                COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY, null);
        verify(dbFinanceProjection).rebuildCompanyAccountBalances(
                COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY, null);
    }

    // ---------------------------------------------------------------------
    // The balance verdict
    // ---------------------------------------------------------------------

    @Test
    void aProjectionWhoseDebitsEqualItsCreditsIsReportedAsBalanced() {
        stubTotals("18450.0000", "18450.0000");

        FinanceAccountBalanceRebuildResponse response = service.rebuildAccountBalancesForAuthenticatedUser(
                PRINCIPAL, COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY);

        assertTrue(response.isBalanced());
        assertEquals(0, response.getTotalClosingDebit().compareTo(new BigDecimal("18450")));
        assertEquals(0, response.getTotalClosingCredit().compareTo(new BigDecimal("18450")));
    }

    @Test
    void theBalanceVerdictIgnoresScaleRatherThanComparingByEquality() {
        // 600 and 600.0000 are the same amount and different BigDecimals. compareTo says balanced;
        // equals would say broken. Switching to equals — or to an assertion on the objects — would
        // report a healthy ledger as unbalanced the moment two SUMs came back at different scales.
        stubTotals("600", "600.0000");

        FinanceAccountBalanceRebuildResponse response = service.rebuildAccountBalancesForAuthenticatedUser(
                PRINCIPAL, COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY);

        assertTrue(response.isBalanced());
    }

    @Test
    void anUnbalancedProjectionIsReportedButNotRefused() {
        // Recorded, not endorsed, and the most consequential of the three notes here. If the
        // rebuilt projection does not balance, the double-entry ledger it was derived from does
        // not balance either — and this method returns 200 with balanced=false, commits the
        // transaction, and audits it as a successful rebuild. The one check capable of noticing a
        // broken ledger is advisory. Whether it should throw is a judgement call (an operator may
        // well want the rebuilt rows in place in order to investigate), but nothing downstream
        // currently reads the flag, so in practice the detection goes nowhere.
        stubTotals("18450.0000", "17900.0000");

        FinanceAccountBalanceRebuildResponse response = service.rebuildAccountBalancesForAuthenticatedUser(
                PRINCIPAL, COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY);

        assertFalse(response.isBalanced());
        verify(financeAuditService).recordEvent(anyString(), anyInt(), nullable(Integer.class), anyString(),
                anyString(), anyString(), any(), anyString());
    }

    // ---------------------------------------------------------------------
    // Audit
    // ---------------------------------------------------------------------

    @Test
    void theRebuildIsAuditedAgainstTheCompanyWithNoBranchScope() {
        service.rebuildAccountBalancesForAuthenticatedUser(PRINCIPAL, COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY);

        verify(financeAuditService).recordEvent(
                eq(PRINCIPAL),
                eq(COMPANY_ID),
                isNull(),
                eq("finance.projection.account_balance.rebuilt"),
                eq("finance_account_balance"),
                eq(FISCAL_PERIOD_ID.toString()),
                any(),
                anyString());
    }

    @Test
    void theAuditPayloadCarriesTheRowCountsAndTheBalanceVerdict() {
        when(dbFinanceProjection.resetAccountBalancesForPeriod(anyInt(), any(), anyString(), nullable(Integer.class)))
                .thenReturn(11);
        when(dbFinanceProjection.rebuildBranchAccountBalances(anyInt(), any(), anyString(), nullable(Integer.class)))
                .thenReturn(22);
        when(dbFinanceProjection.rebuildCompanyAccountBalances(anyInt(), any(), anyString(), nullable(Integer.class)))
                .thenReturn(33);
        when(dbFinanceProjection.countAccountBalanceRows(COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY))
                .thenReturn(44L);
        stubTotals("100.0000", "99.0000");

        service.rebuildAccountBalancesForAuthenticatedUser(PRINCIPAL, COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(financeAuditService).recordEvent(anyString(), anyInt(), nullable(Integer.class), anyString(),
                anyString(), anyString(), payload.capture(), anyString());

        Map<String, Object> recorded = payload.getValue();
        assertEquals(FISCAL_PERIOD_ID.toString(), recorded.get("fiscalPeriodId"));
        assertEquals(CURRENCY, recorded.get("currencyCode"));
        assertEquals(11, recorded.get("resetRowCount"));
        assertEquals(22, recorded.get("branchProjectionRowCount"));
        assertEquals(33, recorded.get("companyProjectionRowCount"));
        assertEquals(44L, recorded.get("totalProjectionRowCount"));
        assertEquals(false, recorded.get("balanced"));
    }

    @Test
    void theAuditEventIsRecordedAfterTheRebuildRatherThanBefore() {
        // An audit written first would claim a rebuild that a later failure rolled back. Both the
        // writes and the audit are inside the same @Transactional boundary, so ordering is what
        // keeps the record honest if the recompute throws.
        InOrder order = inOrder(dbFinanceProjection, financeAuditService);

        service.rebuildAccountBalancesForAuthenticatedUser(PRINCIPAL, COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY);

        order.verify(dbFinanceProjection).rebuildCompanyAccountBalances(
                COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY, ACTOR_USER_ID);
        order.verify(financeAuditService).recordEvent(anyString(), anyInt(), nullable(Integer.class),
                anyString(), anyString(), anyString(), any(), anyString());
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private void stubTotals(String totalClosingDebit, String totalClosingCredit) {
        when(dbFinanceProjection.getCompanyProjectionTotals(COMPANY_ID, FISCAL_PERIOD_ID, CURRENCY))
                .thenReturn(new DbFinanceProjection.ProjectionTotals(
                        new BigDecimal(totalClosingDebit),
                        new BigDecimal(totalClosingCredit)));
    }
}
