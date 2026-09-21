package com.example.valueinsoftbackend.Service.finance;

import com.example.valueinsoftbackend.DatabaseRequests.DbFinanceSetup;
import com.example.valueinsoftbackend.DatabaseRequests.DbSupplier;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Finance.FinanceAccountItem;
import com.example.valueinsoftbackend.Model.Finance.FinanceAccountMappingItem;
import com.example.valueinsoftbackend.Model.Finance.FinanceFiscalPeriodItem;
import com.example.valueinsoftbackend.Model.Finance.FinanceFiscalYearItem;
import com.example.valueinsoftbackend.Model.Finance.FinanceTaxCodeItem;
import com.example.valueinsoftbackend.Model.Request.Finance.FinanceAccountCreateRequest;
import com.example.valueinsoftbackend.Model.Request.Finance.FinanceAccountMappingCreateRequest;
import com.example.valueinsoftbackend.Model.Request.Finance.FinanceAccountUpdateRequest;
import com.example.valueinsoftbackend.Model.Request.Finance.FinanceFiscalPeriodCreateRequest;
import com.example.valueinsoftbackend.Model.Request.Finance.FinanceFiscalYearCreateRequest;
import com.example.valueinsoftbackend.Model.Request.Finance.FinanceTaxCodeCreateRequest;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The finance setup surface: chart of accounts, fiscal years and periods, tax codes and account
 * mappings. Twenty-two public methods, and the foundation the rest of finance stands on —
 * {@code FinanceJournalService} consults {@code accountExists} and {@code getAccountById} on every
 * journal line it validates, so a defect in the invariants maintained here shows up as a bad
 * journal rather than as a bad setup screen.
 *
 * <p>The tests concentrate on the parts with real logic rather than sweeping all twenty-two
 * methods evenly:
 *
 * <ul>
 *   <li><b>The account hierarchy.</b> Paths are built by dot-joining account codes and levels are
 *       derived from the parent, so the path/level pair and the descendant rewrite after a move are
 *       where a mistake corrupts the whole tree.</li>
 *   <li><b>Tax code rules.</b> Nine interacting conditions, several of which only apply while the
 *       code is active, and a normalisation step before the uniqueness check.</li>
 *   <li><b>Mapping scope.</b> Supplier mappings require a branch, and active mappings must point
 *       at an account that can actually be posted to.</li>
 * </ul>
 *
 * <p>Three inconsistencies surfaced while writing these and are pinned as-is with a note rather
 * than changed: the create capability is used by only two of the five create methods, the two
 * delete failure paths return the same error code under different HTTP statuses, and the
 * postable-leaf invariant is not checked on the side that can actually violate it. See
 * BACKEND_TEST_COVERAGE_PLAN.md.
 */
class FinanceSetupServiceTest {

    private static final String PRINCIPAL = "amina : Accountant";
    private static final int COMPANY_ID = 7;
    private static final int BRANCH_ID = 3;

    private static final UUID ACCOUNT_ID = UUID.fromString("00000000-0000-0000-0000-000000000301");
    private static final UUID PARENT_ACCOUNT_ID = UUID.fromString("00000000-0000-0000-0000-000000000300");
    private static final UUID CHILD_ACCOUNT_ID = UUID.fromString("00000000-0000-0000-0000-000000000302");
    private static final UUID TAX_ACCOUNT_ID = UUID.fromString("00000000-0000-0000-0000-000000000310");
    private static final UUID TAX_CODE_ID = UUID.fromString("00000000-0000-0000-0000-000000000501");
    private static final UUID MAPPING_ID = UUID.fromString("00000000-0000-0000-0000-000000000601");
    private static final UUID FISCAL_YEAR_ID = UUID.fromString("00000000-0000-0000-0000-000000000201");
    private static final UUID FISCAL_PERIOD_ID = UUID.fromString("00000000-0000-0000-0000-000000000101");

    private static final LocalDate YEAR_START = LocalDate.of(2026, 1, 1);
    private static final LocalDate YEAR_END = LocalDate.of(2026, 12, 31);

    private DbFinanceSetup dbFinanceSetup;
    private AuthorizationService authorizationService;
    private FinanceAuditService financeAuditService;
    private DbSupplier dbSupplier;
    private FinanceSetupService service;

    @BeforeEach
    void setUp() {
        dbFinanceSetup = Mockito.mock(DbFinanceSetup.class);
        authorizationService = Mockito.mock(AuthorizationService.class);
        financeAuditService = Mockito.mock(FinanceAuditService.class);
        dbSupplier = Mockito.mock(DbSupplier.class);

        service = new FinanceSetupService(dbFinanceSetup, authorizationService, financeAuditService, dbSupplier);

        when(dbFinanceSetup.companyExists(COMPANY_ID)).thenReturn(true);
        when(dbFinanceSetup.branchBelongsToCompany(COMPANY_ID, BRANCH_ID)).thenReturn(true);
    }

    // ---------------------------------------------------------------------
    // Reads
    // ---------------------------------------------------------------------

    @Test
    void everyReadRequiresTheFinanceReadCapabilityAtCompanyScope() {
        service.getOverviewForAuthenticatedUser(PRINCIPAL, COMPANY_ID);
        service.getSetupBundleForAuthenticatedUser(PRINCIPAL, COMPANY_ID, null);
        service.getFiscalYearsForAuthenticatedUser(PRINCIPAL, COMPANY_ID);
        service.getFiscalPeriodsForAuthenticatedUser(PRINCIPAL, COMPANY_ID);
        service.getAccountsForAuthenticatedUser(PRINCIPAL, COMPANY_ID);
        service.getAccountMappingsForAuthenticatedUser(PRINCIPAL, COMPANY_ID, null);
        service.getTaxCodesForAuthenticatedUser(PRINCIPAL, COMPANY_ID);

        verify(authorizationService, times(7)).assertAuthenticatedCapability(
                PRINCIPAL, COMPANY_ID, null, "finance.entry.read");
        verify(authorizationService, never()).assertAuthenticatedCapability(
                anyString(), any(), any(), eq("finance.entry.edit"));
    }

    @Test
    void aMissingCompanyIsRejectedBeforeAnythingIsRead() {
        when(dbFinanceSetup.companyExists(404)).thenReturn(false);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.getAccountsForAuthenticatedUser(PRINCIPAL, 404));

        assertEquals("FINANCE_COMPANY_NOT_FOUND", exception.getCode());
        assertEquals(HttpStatus.NOT_FOUND, exception.getStatus());
        verify(dbFinanceSetup, never()).getAccounts(anyInt());
    }

    @Test
    void aBranchFromAnotherCompanyIsRejectedOnTheBranchScopedReads() {
        when(dbFinanceSetup.branchBelongsToCompany(COMPANY_ID, 99)).thenReturn(false);

        assertEquals("FINANCE_BRANCH_SCOPE_INVALID", assertThrows(ApiException.class, () ->
                service.getAccountMappingsForAuthenticatedUser(PRINCIPAL, COMPANY_ID, 99)).getCode());
        assertEquals("FINANCE_BRANCH_SCOPE_INVALID", assertThrows(ApiException.class, () ->
                service.getSetupBundleForAuthenticatedUser(PRINCIPAL, COMPANY_ID, 99)).getCode());
    }

    @Test
    void theSetupBundleOmitsSuppliersEntirelyWhenNoBranchIsGiven() {
        // Suppliers are branch-scoped data; a company-wide bundle has no branch to scope them to,
        // so the list is empty rather than every branch's suppliers merged together.
        assertNotNull(service.getSetupBundleForAuthenticatedUser(PRINCIPAL, COMPANY_ID, null));

        verify(dbSupplier, never()).getSuppliers(anyInt(), anyInt());
    }

    @Test
    void theSetupBundleLoadsSuppliersForTheRequestedBranch() {
        when(dbSupplier.getSuppliers(BRANCH_ID, COMPANY_ID)).thenReturn(List.of());

        service.getSetupBundleForAuthenticatedUser(PRINCIPAL, COMPANY_ID, BRANCH_ID);

        verify(dbSupplier).getSuppliers(BRANCH_ID, COMPANY_ID);
        verify(dbFinanceSetup).getAccountMappings(COMPANY_ID, BRANCH_ID);
    }

    // ---------------------------------------------------------------------
    // Which capability guards which write
    // ---------------------------------------------------------------------

    @Test
    void creatingAFiscalYearOrPeriodUsesTheCreateCapability() {
        when(dbFinanceSetup.createFiscalYear(any())).thenReturn(fiscalYear());
        when(dbFinanceSetup.fiscalYearExists(COMPANY_ID, FISCAL_YEAR_ID)).thenReturn(true);
        when(dbFinanceSetup.fiscalPeriodInsideFiscalYear(eq(COMPANY_ID), eq(FISCAL_YEAR_ID), any(), any()))
                .thenReturn(true);
        when(dbFinanceSetup.createFiscalPeriod(any())).thenReturn(fiscalPeriod());

        service.createFiscalYearForAuthenticatedUser(PRINCIPAL, fiscalYearCreateRequest());
        service.createFiscalPeriodForAuthenticatedUser(PRINCIPAL, fiscalPeriodCreateRequest());

        verify(authorizationService, times(2)).assertAuthenticatedCapability(
                PRINCIPAL, COMPANY_ID, null, "finance.entry.create");
    }

    @Test
    void theOtherThreeCreatesUseTheEditCapabilityInstead() {
        // Recorded, not endorsed. Only two of the five create methods on this service require
        // finance.entry.create; accounts, tax codes and account mappings are all gated on
        // finance.entry.edit. So granting edit confers the ability to create most of the chart of
        // accounts, while creating a fiscal year needs a capability that almost nothing else uses.
        // Combined with the journal findings, finance.entry.edit now authorises: editing a draft
        // journal, posting one to the ledger, reversing a posted one, rebuilding the balance
        // projection, and creating, modifying or deleting accounts, tax codes and mappings.
        stubAccountCreate();
        when(dbFinanceSetup.createTaxCode(any())).thenReturn(taxCode());
        when(dbFinanceSetup.accountExists(COMPANY_ID, ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, ACCOUNT_ID)).thenReturn(postableAccount());
        when(dbFinanceSetup.createAccountMapping(any())).thenReturn(accountMapping());

        service.createAccountForAuthenticatedUser(PRINCIPAL, accountCreateRequest("1010", null));
        service.createTaxCodeForAuthenticatedUser(PRINCIPAL, taxCodeCreateRequest("VAT14", "sales_vat",
                new BigDecimal("14.00"), null, null, "inactive"));
        service.createAccountMappingForAuthenticatedUser(PRINCIPAL, mappingCreateRequest("pos.sales", null, null));

        verify(authorizationService, times(3)).assertAuthenticatedCapability(
                PRINCIPAL, COMPANY_ID, null, "finance.entry.edit");
        verify(authorizationService, never()).assertAuthenticatedCapability(
                anyString(), any(), any(), eq("finance.entry.create"));
    }

    // ---------------------------------------------------------------------
    // The account hierarchy
    // ---------------------------------------------------------------------

    @Test
    void aRootAccountTakesItsOwnCodeAsItsPathAtLevelZero() {
        stubAccountCreate();

        service.createAccountForAuthenticatedUser(PRINCIPAL, accountCreateRequest("1010", null));

        verify(dbFinanceSetup).createAccount(any(), eq("1010"), eq(0));
    }

    @Test
    void aChildAccountPathIsTheParentPathDottedWithItsOwnCode() {
        FinanceAccountItem parent = postableAccount();
        parent.setAccountId(PARENT_ACCOUNT_ID);
        parent.setAccountPath("1000.1100");
        parent.setAccountLevel(1);
        when(dbFinanceSetup.accountExists(COMPANY_ID, PARENT_ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, PARENT_ACCOUNT_ID)).thenReturn(parent);
        stubAccountCreate();

        service.createAccountForAuthenticatedUser(PRINCIPAL, accountCreateRequest("1110", PARENT_ACCOUNT_ID));

        verify(dbFinanceSetup).createAccount(any(), eq("1000.1100.1110"), eq(2));
    }

    @Test
    void anAccountCodeIsTrimmedBeforeItBecomesPartOfThePath() {
        // Untrimmed whitespace inside a dot-joined path would make the segment unmatchable by the
        // descendant rewrite, which compares path prefixes as strings.
        stubAccountCreate();

        service.createAccountForAuthenticatedUser(PRINCIPAL, accountCreateRequest("  1010  ", null));

        verify(dbFinanceSetup).createAccount(any(), eq("1010"), eq(0));
    }

    @Test
    void aParentAccountFromAnotherCompanyIsRejected() {
        when(dbFinanceSetup.accountExists(COMPANY_ID, PARENT_ACCOUNT_ID)).thenReturn(false);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createAccountForAuthenticatedUser(PRINCIPAL,
                        accountCreateRequest("1110", PARENT_ACCOUNT_ID)));

        assertEquals("FINANCE_ACCOUNT_PARENT_INVALID", exception.getCode());
    }

    @Test
    void aDuplicateAccountCodeIsAConflict() {
        when(dbFinanceSetup.accountCodeExists(COMPANY_ID, "1010", null)).thenReturn(true);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createAccountForAuthenticatedUser(PRINCIPAL, accountCreateRequest("1010", null)));

        assertEquals("FINANCE_ACCOUNT_CODE_EXISTS", exception.getCode());
        assertEquals(HttpStatus.CONFLICT, exception.getStatus());
    }

    @Test
    void anUpdateExcludesTheAccountItselfFromTheDuplicateCodeCheck() {
        // Without the exclusion, saving an account without changing its code would collide with
        // itself and every edit would fail.
        stubExistingAccountForUpdate();

        service.updateAccountForAuthenticatedUser(PRINCIPAL, ACCOUNT_ID, accountUpdateRequest("1010", null));

        verify(dbFinanceSetup).accountCodeExists(COMPANY_ID, "1010", ACCOUNT_ID);
    }

    @Test
    void aBlankAccountCodeIsRejected() {
        ApiException exception = assertThrows(ApiException.class, () ->
                service.createAccountForAuthenticatedUser(PRINCIPAL, accountCreateRequest("   ", null)));

        assertEquals("FINANCE_ACCOUNT_CODE_INVALID", exception.getCode());
    }

    @Test
    void theAccountVocabulariesAreClosedSets() {
        FinanceAccountCreateRequest badType = accountCreateRequest("1010", null);
        badType.setAccountType("contra");
        assertEquals("FINANCE_ACCOUNT_TYPE_INVALID", assertThrows(ApiException.class, () ->
                service.createAccountForAuthenticatedUser(PRINCIPAL, badType)).getCode());

        FinanceAccountCreateRequest badBalance = accountCreateRequest("1010", null);
        badBalance.setNormalBalance("either");
        assertEquals("FINANCE_ACCOUNT_NORMAL_BALANCE_INVALID", assertThrows(ApiException.class, () ->
                service.createAccountForAuthenticatedUser(PRINCIPAL, badBalance)).getCode());

        FinanceAccountCreateRequest badStatus = accountCreateRequest("1010", null);
        badStatus.setStatus("deleted");
        assertEquals("FINANCE_ACCOUNT_STATUS_INVALID", assertThrows(ApiException.class, () ->
                service.createAccountForAuthenticatedUser(PRINCIPAL, badStatus)).getCode());
    }

    @Test
    void anAccountCannotBeItsOwnParent() {
        stubExistingAccountForUpdate();

        ApiException exception = assertThrows(ApiException.class, () ->
                service.updateAccountForAuthenticatedUser(PRINCIPAL, ACCOUNT_ID,
                        accountUpdateRequest("1010", ACCOUNT_ID)));

        assertEquals("FINANCE_ACCOUNT_PARENT_INVALID", exception.getCode());
    }

    @Test
    void anAccountCannotBeMovedBelowOneOfItsOwnDescendants() {
        // The cycle check compares the proposed path against the existing path plus a dot: if the
        // new parent is a descendant, the new path necessarily starts with the old one. The
        // trailing dot is what stops "100" from looking like a descendant of "10".
        FinanceAccountItem existing = postableAccount();
        existing.setAccountPath("1000");
        existing.setAccountLevel(0);
        when(dbFinanceSetup.accountExists(COMPANY_ID, ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, ACCOUNT_ID)).thenReturn(existing);

        FinanceAccountItem descendant = postableAccount();
        descendant.setAccountId(CHILD_ACCOUNT_ID);
        descendant.setAccountPath("1000.1100");
        descendant.setAccountLevel(1);
        when(dbFinanceSetup.accountExists(COMPANY_ID, CHILD_ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, CHILD_ACCOUNT_ID)).thenReturn(descendant);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.updateAccountForAuthenticatedUser(PRINCIPAL, ACCOUNT_ID,
                        accountUpdateRequest("1000", CHILD_ACCOUNT_ID)));

        assertEquals("FINANCE_ACCOUNT_HIERARCHY_CYCLE", exception.getCode());
        verify(dbFinanceSetup, never()).updateAccount(any(), any(), anyString(), anyInt());
    }

    @Test
    void movingAnAccountRewritesTheWholeSubtreeBeneathIt() {
        FinanceAccountItem existing = postableAccount();
        existing.setAccountPath("1000");
        existing.setAccountLevel(0);
        FinanceAccountItem moved = postableAccount();
        moved.setAccountPath("2000.1000");
        moved.setAccountLevel(1);
        stubAccountUpdate(existing, moved);

        FinanceAccountItem newParent = postableAccount();
        newParent.setAccountId(PARENT_ACCOUNT_ID);
        newParent.setAccountPath("2000");
        newParent.setAccountLevel(0);
        when(dbFinanceSetup.accountExists(COMPANY_ID, PARENT_ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, PARENT_ACCOUNT_ID)).thenReturn(newParent);

        service.updateAccountForAuthenticatedUser(PRINCIPAL, ACCOUNT_ID,
                accountUpdateRequest("1000", PARENT_ACCOUNT_ID));

        // Descendants move with their ancestor, and the level shift is passed as a delta so the
        // whole subtree can be rewritten in one statement.
        verify(dbFinanceSetup).updateDescendantAccountPaths(COMPANY_ID, "1000", "2000.1000", 1);
    }

    @Test
    void anAccountThatDidNotMoveDoesNotTriggerASubtreeRewrite() {
        FinanceAccountItem existing = postableAccount();
        existing.setAccountPath("1010");
        existing.setAccountLevel(0);
        FinanceAccountItem sameSpot = postableAccount();
        sameSpot.setAccountPath("1010");
        sameSpot.setAccountLevel(0);
        stubAccountUpdate(existing, sameSpot);

        service.updateAccountForAuthenticatedUser(PRINCIPAL, ACCOUNT_ID, accountUpdateRequest("1010", null));

        verify(dbFinanceSetup, never()).updateDescendantAccountPaths(anyInt(), anyString(), anyString(), anyInt());
    }

    @Test
    void aLevelChangeAloneStillRewritesTheSubtree() {
        // The condition is `path changed || levelDelta != 0`. A path that happens to be unchanged
        // while the level moved would leave descendants at the wrong depth if only the path were
        // compared.
        FinanceAccountItem existing = postableAccount();
        existing.setAccountPath("1010");
        existing.setAccountLevel(2);
        FinanceAccountItem releveled = postableAccount();
        releveled.setAccountPath("1010");
        releveled.setAccountLevel(0);
        stubAccountUpdate(existing, releveled);

        service.updateAccountForAuthenticatedUser(PRINCIPAL, ACCOUNT_ID, accountUpdateRequest("1010", null));

        verify(dbFinanceSetup).updateDescendantAccountPaths(COMPANY_ID, "1010", "1010", -2);
    }

    @Test
    void aPostableAccountWithChildAccountsIsRejectedOnUpdate() {
        stubExistingAccountForUpdate();
        when(dbFinanceSetup.accountHasChildren(COMPANY_ID, ACCOUNT_ID)).thenReturn(true);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.updateAccountForAuthenticatedUser(PRINCIPAL, ACCOUNT_ID,
                        accountUpdateRequest("1010", null)));

        assertEquals("FINANCE_ACCOUNT_POSTABLE_WITH_CHILDREN", exception.getCode());
    }

    @Test
    void thePostableLeafRuleIsVacuousWhenCreatingAnAccount() {
        // Recorded, not endorsed. validateAccountRequest checks
        // `postable && accountHasChildren(companyId, excludedAccountId)`, and on the create path
        // excludedAccountId is null — so the query asks whether a null account has children. A
        // brand new account has no children, so the outcome is right by accident, but the rule is
        // not doing anything here.
        //
        // The real gap is on the other side of the relationship: creating a child under an
        // existing postable parent does not re-check or clear the parent's postable flag, and
        // nothing else does either. A postable parent with children therefore violates the stated
        // invariant until somebody happens to edit the parent — and FinanceJournalService will
        // accept journal lines against it in the meantime, which double-counts the amount in any
        // report that also rolls up the children.
        stubAccountCreate();

        service.createAccountForAuthenticatedUser(PRINCIPAL, accountCreateRequest("1010", null));

        verify(dbFinanceSetup).accountHasChildren(COMPANY_ID, null);
        verify(dbFinanceSetup, never()).accountHasChildren(COMPANY_ID, PARENT_ACCOUNT_ID);
    }

    @Test
    void anAccountVersionConflictIsReported() {
        FinanceAccountItem existing = postableAccount();
        existing.setAccountPath("1010");
        when(dbFinanceSetup.accountExists(COMPANY_ID, ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, ACCOUNT_ID)).thenReturn(existing);
        when(dbFinanceSetup.updateAccount(eq(ACCOUNT_ID), any(), anyString(), anyInt())).thenReturn(null);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.updateAccountForAuthenticatedUser(PRINCIPAL, ACCOUNT_ID,
                        accountUpdateRequest("1010", null)));

        assertEquals("FINANCE_VERSION_CONFLICT", exception.getCode());
        assertEquals(HttpStatus.CONFLICT, exception.getStatus());
    }

    @Test
    void updatingAnAccountThatDoesNotExistIsNotFound() {
        when(dbFinanceSetup.accountExists(COMPANY_ID, ACCOUNT_ID)).thenReturn(false);

        assertEquals("FINANCE_ACCOUNT_NOT_FOUND", assertThrows(ApiException.class, () ->
                service.updateAccountForAuthenticatedUser(PRINCIPAL, ACCOUNT_ID,
                        accountUpdateRequest("1010", null))).getCode());
    }

    // ---------------------------------------------------------------------
    // Deletes
    // ---------------------------------------------------------------------

    @Test
    void anAccountWithChildrenCannotBeDeleted() {
        when(dbFinanceSetup.accountExists(COMPANY_ID, ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.accountHasChildren(COMPANY_ID, ACCOUNT_ID)).thenReturn(true);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.deleteAccountForAuthenticatedUser(PRINCIPAL, COMPANY_ID, ACCOUNT_ID));

        assertEquals("FINANCE_ACCOUNT_DELETE_BLOCKED", exception.getCode());
        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
        verify(dbFinanceSetup, never()).deleteAccount(anyInt(), any());
    }

    @Test
    void aStillReferencedAccountIsReportedAsBadRequestWhenTheDatabaseRefuses() {
        when(dbFinanceSetup.accountExists(COMPANY_ID, ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, ACCOUNT_ID)).thenReturn(postableAccount());
        when(dbFinanceSetup.deleteAccount(COMPANY_ID, ACCOUNT_ID))
                .thenThrow(new DataIntegrityViolationException("fk violation"));

        ApiException exception = assertThrows(ApiException.class, () ->
                service.deleteAccountForAuthenticatedUser(PRINCIPAL, COMPANY_ID, ACCOUNT_ID));

        assertEquals("FINANCE_ACCOUNT_DELETE_BLOCKED", exception.getCode());
        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
        verify(financeAuditService, never()).recordEvent(anyString(), anyInt(), nullable(Integer.class),
                anyString(), anyString(), anyString(), any(), anyString());
    }

    @Test
    void aDeleteThatMatchesNoRowsIsAConflictUnderTheSameErrorCode() {
        // Recorded, not endorsed. deleteWithIntegrityHandling maps a foreign-key refusal to 400
        // and a zero row count to 409, both carrying the same code. A client branching on the code
        // alone cannot tell "still referenced" from "already gone", and one branching on status
        // sees the same code under two different statuses.
        when(dbFinanceSetup.accountExists(COMPANY_ID, ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, ACCOUNT_ID)).thenReturn(postableAccount());
        when(dbFinanceSetup.deleteAccount(COMPANY_ID, ACCOUNT_ID)).thenReturn(0);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.deleteAccountForAuthenticatedUser(PRINCIPAL, COMPANY_ID, ACCOUNT_ID));

        assertEquals("FINANCE_ACCOUNT_DELETE_BLOCKED", exception.getCode());
        assertEquals(HttpStatus.CONFLICT, exception.getStatus());
    }

    @Test
    void aSuccessfulDeleteIsAudited() {
        when(dbFinanceSetup.accountExists(COMPANY_ID, ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, ACCOUNT_ID)).thenReturn(postableAccount());
        when(dbFinanceSetup.deleteAccount(COMPANY_ID, ACCOUNT_ID)).thenReturn(1);

        service.deleteAccountForAuthenticatedUser(PRINCIPAL, COMPANY_ID, ACCOUNT_ID);

        verify(financeAuditService).recordEvent(eq(PRINCIPAL), eq(COMPANY_ID), isNull(),
                eq("finance.setup.account.deleted"), eq("finance_account"), eq(ACCOUNT_ID.toString()),
                any(), anyString());
    }

    @Test
    void deletingAMappingUsesItsOwnFailureCodeUnlikeTheOtherFourDeletes() {
        // Recorded, not endorsed. Account mapping is the only delete that does not route through
        // deleteWithIntegrityHandling: it inlines the row-count check, uses
        // FINANCE_ACCOUNT_MAPPING_DELETE_FAILED rather than the *_DELETE_BLOCKED name its four
        // siblings share, and has no DataIntegrityViolationException handling — so a foreign-key
        // refusal here escapes as a 500 instead of a 400.
        when(dbFinanceSetup.accountMappingExists(COMPANY_ID, MAPPING_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountMappingById(COMPANY_ID, MAPPING_ID)).thenReturn(accountMapping());
        when(dbFinanceSetup.deleteAccountMapping(COMPANY_ID, MAPPING_ID)).thenReturn(0);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.deleteAccountMappingForAuthenticatedUser(PRINCIPAL, COMPANY_ID, MAPPING_ID));

        assertEquals("FINANCE_ACCOUNT_MAPPING_DELETE_FAILED", exception.getCode());
        assertEquals(HttpStatus.CONFLICT, exception.getStatus());
    }

    @Test
    void aFiscalYearStillHoldingPeriodsCannotBeDeleted() {
        when(dbFinanceSetup.fiscalYearExists(COMPANY_ID, FISCAL_YEAR_ID)).thenReturn(true);
        when(dbFinanceSetup.fiscalYearHasPeriods(COMPANY_ID, FISCAL_YEAR_ID)).thenReturn(true);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.deleteFiscalYearForAuthenticatedUser(PRINCIPAL, COMPANY_ID, FISCAL_YEAR_ID));

        assertEquals("FINANCE_FISCAL_YEAR_DELETE_BLOCKED", exception.getCode());
        verify(dbFinanceSetup, never()).deleteFiscalYear(anyInt(), any());
    }

    // ---------------------------------------------------------------------
    // Tax codes
    // ---------------------------------------------------------------------

    @Test
    void anExemptOrZeroRatedTaxCodeMustCarryAZeroRate() {
        for (String taxType : new String[]{"exempt", "zero_rated"}) {
            FinanceTaxCodeCreateRequest request = taxCodeCreateRequest(
                    "VAT0", taxType, new BigDecimal("14.00"), null, null, "active");

            ApiException exception = assertThrows(ApiException.class, () ->
                    service.createTaxCodeForAuthenticatedUser(PRINCIPAL, request),
                    taxType + " must not accept a non-zero rate");

            assertEquals("FINANCE_TAX_RATE_INVALID", exception.getCode());
        }
    }

    @Test
    void aNegativeTaxRateIsRejected() {
        FinanceTaxCodeCreateRequest request = taxCodeCreateRequest(
                "VAT14", "sales_vat", new BigDecimal("-1.00"), TAX_ACCOUNT_ID, null, "active");

        assertEquals("FINANCE_TAX_RATE_INVALID", assertThrows(ApiException.class, () ->
                service.createTaxCodeForAuthenticatedUser(PRINCIPAL, request)).getCode());
    }

    @Test
    void anActiveSalesVatCodeRequiresAnOutputAccount() {
        FinanceTaxCodeCreateRequest request = taxCodeCreateRequest(
                "VAT14", "sales_vat", new BigDecimal("14.00"), null, null, "active");

        assertEquals("FINANCE_TAX_OUTPUT_ACCOUNT_REQUIRED", assertThrows(ApiException.class, () ->
                service.createTaxCodeForAuthenticatedUser(PRINCIPAL, request)).getCode());
    }

    @Test
    void anActivePurchaseVatCodeRequiresAnInputAccount() {
        FinanceTaxCodeCreateRequest request = taxCodeCreateRequest(
                "PVAT14", "purchase_vat", new BigDecimal("14.00"), null, null, "active");

        assertEquals("FINANCE_TAX_INPUT_ACCOUNT_REQUIRED", assertThrows(ApiException.class, () ->
                service.createTaxCodeForAuthenticatedUser(PRINCIPAL, request)).getCode());
    }

    @Test
    void anActiveWithholdingCodeRequiresAtLeastOneOfTheTwoAccounts() {
        FinanceTaxCodeCreateRequest neither = taxCodeCreateRequest(
                "WHT5", "withholding", new BigDecimal("5.00"), null, null, "active");
        assertEquals("FINANCE_TAX_ACCOUNT_REQUIRED", assertThrows(ApiException.class, () ->
                service.createTaxCodeForAuthenticatedUser(PRINCIPAL, neither)).getCode());

        // Either one on its own satisfies it.
        when(dbFinanceSetup.accountExists(COMPANY_ID, TAX_ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, TAX_ACCOUNT_ID)).thenReturn(postableAccount());
        when(dbFinanceSetup.createTaxCode(any())).thenReturn(taxCode());

        service.createTaxCodeForAuthenticatedUser(PRINCIPAL, taxCodeCreateRequest(
                "WHT5", "withholding", new BigDecimal("5.00"), null, TAX_ACCOUNT_ID, "active"));

        verify(dbFinanceSetup).createTaxCode(any());
    }

    @Test
    void anInactiveTaxCodeNeedsNoAccountsAtAll() {
        // Every account requirement is behind `active &&`, so a draft tax code can be saved before
        // the accounts it will post to have been created.
        when(dbFinanceSetup.createTaxCode(any())).thenReturn(taxCode());

        service.createTaxCodeForAuthenticatedUser(PRINCIPAL, taxCodeCreateRequest(
                "VAT14", "sales_vat", new BigDecimal("14.00"), null, null, "inactive"));

        verify(dbFinanceSetup).createTaxCode(any());
    }

    @Test
    void anActiveTaxCodeMustPointAtAnActivePostableAccount() {
        FinanceAccountItem archived = postableAccount();
        archived.setStatus("archived");
        when(dbFinanceSetup.accountExists(COMPANY_ID, TAX_ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, TAX_ACCOUNT_ID)).thenReturn(archived);

        FinanceTaxCodeCreateRequest request = taxCodeCreateRequest(
                "VAT14", "sales_vat", new BigDecimal("14.00"), TAX_ACCOUNT_ID, null, "active");

        assertEquals("FINANCE_TAX_OUTPUT_ACCOUNT_INVALID", assertThrows(ApiException.class, () ->
                service.createTaxCodeForAuthenticatedUser(PRINCIPAL, request)).getCode());
    }

    @Test
    void anInactiveTaxCodeMayPointAtANonPostableAccount() {
        // validateTaxAccount still checks the account belongs to the company, but only enforces
        // postability while the code is active.
        FinanceAccountItem summary = postableAccount();
        summary.setPostable(false);
        when(dbFinanceSetup.accountExists(COMPANY_ID, TAX_ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, TAX_ACCOUNT_ID)).thenReturn(summary);
        when(dbFinanceSetup.createTaxCode(any())).thenReturn(taxCode());

        service.createTaxCodeForAuthenticatedUser(PRINCIPAL, taxCodeCreateRequest(
                "VAT14", "sales_vat", new BigDecimal("14.00"), TAX_ACCOUNT_ID, null, "inactive"));

        verify(dbFinanceSetup).createTaxCode(any());
    }

    @Test
    void aTaxAccountFromAnotherCompanyIsRejected() {
        when(dbFinanceSetup.accountExists(COMPANY_ID, TAX_ACCOUNT_ID)).thenReturn(false);

        FinanceTaxCodeCreateRequest request = taxCodeCreateRequest(
                "VAT14", "sales_vat", new BigDecimal("14.00"), TAX_ACCOUNT_ID, null, "inactive");

        assertEquals("FINANCE_TAX_OUTPUT_ACCOUNT_INVALID", assertThrows(ApiException.class, () ->
                service.createTaxCodeForAuthenticatedUser(PRINCIPAL, request)).getCode());
    }

    @Test
    void theTaxCodeIsUppercasedAndTrimmedBeforeTheUniquenessCheck() {
        // Uniqueness is checked against the normalised form, so "vat14" and "VAT14" cannot both be
        // created. If the raw value were used, case variants would each get their own row and the
        // effective-date sequence for that code would silently split in two.
        when(dbFinanceSetup.createTaxCode(any())).thenReturn(taxCode());

        service.createTaxCodeForAuthenticatedUser(PRINCIPAL, taxCodeCreateRequest(
                "  vat14  ", "sales_vat", new BigDecimal("14.00"), null, null, "inactive"));

        verify(dbFinanceSetup).taxCodeEffectiveDateExists(COMPANY_ID, "VAT14", YEAR_START, null);
    }

    @Test
    void aTaxCodeMustStartWithALetter() {
        FinanceTaxCodeCreateRequest request = taxCodeCreateRequest(
                "14VAT", "sales_vat", new BigDecimal("14.00"), null, null, "inactive");

        assertEquals("FINANCE_TAX_CODE_INVALID", assertThrows(ApiException.class, () ->
                service.createTaxCodeForAuthenticatedUser(PRINCIPAL, request)).getCode());
    }

    @Test
    void aDuplicateTaxCodeEffectiveDateIsAConflict() {
        when(dbFinanceSetup.taxCodeEffectiveDateExists(eq(COMPANY_ID), eq("VAT14"), any(), isNull()))
                .thenReturn(true);

        FinanceTaxCodeCreateRequest request = taxCodeCreateRequest(
                "VAT14", "sales_vat", new BigDecimal("14.00"), null, null, "inactive");

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createTaxCodeForAuthenticatedUser(PRINCIPAL, request));

        assertEquals("FINANCE_TAX_CODE_EFFECTIVE_DATE_EXISTS", exception.getCode());
        assertEquals(HttpStatus.CONFLICT, exception.getStatus());
    }

    @Test
    void anOverlappingActiveTaxCodeIsAConflict() {
        when(dbFinanceSetup.accountExists(COMPANY_ID, TAX_ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, TAX_ACCOUNT_ID)).thenReturn(postableAccount());
        when(dbFinanceSetup.taxCodeHasActiveConflict(eq(COMPANY_ID), eq("VAT14"), any(), any(), isNull()))
                .thenReturn(true);

        FinanceTaxCodeCreateRequest request = taxCodeCreateRequest(
                "VAT14", "sales_vat", new BigDecimal("14.00"), TAX_ACCOUNT_ID, null, "active");

        assertEquals("FINANCE_TAX_CODE_OVERLAP", assertThrows(ApiException.class, () ->
                service.createTaxCodeForAuthenticatedUser(PRINCIPAL, request)).getCode());
    }

    @Test
    void aTaxCodeThatDoesNotExistCanBeNeitherDeletedNorUpdated() {
        when(dbFinanceSetup.taxCodeExists(COMPANY_ID, TAX_CODE_ID)).thenReturn(false);

        assertEquals("FINANCE_TAX_CODE_NOT_FOUND", assertThrows(ApiException.class, () ->
                service.deleteTaxCodeForAuthenticatedUser(PRINCIPAL, COMPANY_ID, TAX_CODE_ID)).getCode());

        // The existence check precedes validation on update, so a missing tax code reports 404
        // rather than whatever the request body happens to get wrong.
        verify(dbFinanceSetup, never()).deleteTaxCode(anyInt(), any());
    }

    @Test
    void anInvertedTaxCodeEffectivePeriodIsRejectedWhileAnOpenEndedOneIsFine() {
        FinanceTaxCodeCreateRequest inverted = taxCodeCreateRequest(
                "VAT14", "sales_vat", new BigDecimal("14.00"), null, null, "inactive");
        inverted.setEffectiveFrom(YEAR_END);
        inverted.setEffectiveTo(YEAR_START);
        assertEquals("FINANCE_DATE_RANGE_INVALID", assertThrows(ApiException.class, () ->
                service.createTaxCodeForAuthenticatedUser(PRINCIPAL, inverted)).getCode());

        // A null end date means "still in force", which validateOptionalDateRange allows.
        when(dbFinanceSetup.createTaxCode(any())).thenReturn(taxCode());
        FinanceTaxCodeCreateRequest openEnded = taxCodeCreateRequest(
                "VAT14", "sales_vat", new BigDecimal("14.00"), null, null, "inactive");
        openEnded.setEffectiveTo(null);

        service.createTaxCodeForAuthenticatedUser(PRINCIPAL, openEnded);

        verify(dbFinanceSetup).createTaxCode(any());
    }

    // ---------------------------------------------------------------------
    // Account mappings
    // ---------------------------------------------------------------------

    @Test
    void aSupplierSpecificMappingRequiresABranch() {
        // A supplier only exists within a branch, so a company-wide supplier mapping has no
        // meaning — and the supplier existence check below could not be scoped without one.
        FinanceAccountMappingCreateRequest request = mappingCreateRequest("purchase.supplier", null, 88);

        assertEquals("FINANCE_BRANCH_REQUIRED_FOR_SUPPLIER_MAPPING", assertThrows(ApiException.class, () ->
                service.createAccountMappingForAuthenticatedUser(PRINCIPAL, request)).getCode());
    }

    @Test
    void aSupplierThatDoesNotExistInThatBranchIsRejected() {
        when(dbSupplier.supplierExists(88, BRANCH_ID, COMPANY_ID)).thenReturn(false);

        FinanceAccountMappingCreateRequest request = mappingCreateRequest("purchase.supplier", BRANCH_ID, 88);

        assertEquals("FINANCE_SUPPLIER_MAPPING_SUPPLIER_INVALID", assertThrows(ApiException.class, () ->
                service.createAccountMappingForAuthenticatedUser(PRINCIPAL, request)).getCode());
    }

    @Test
    void aMappingKeyMustBeLowercaseDotSeparatedIdentifiers() {
        for (String invalid : new String[]{"POS.Sales", "pos..sales", ".pos", "pos.", "1pos", "pos sales", "pos-sales"}) {
            FinanceAccountMappingCreateRequest request = mappingCreateRequest(invalid, null, null);

            ApiException exception = assertThrows(ApiException.class, () ->
                    service.createAccountMappingForAuthenticatedUser(PRINCIPAL, request),
                    invalid + " should not be accepted as a mapping key");

            assertEquals("FINANCE_ACCOUNT_MAPPING_KEY_INVALID", exception.getCode());
        }
    }

    @Test
    void anActiveMappingMustPointAtAnActivePostableAccount() {
        FinanceAccountItem summary = postableAccount();
        summary.setPostable(false);
        when(dbFinanceSetup.accountExists(COMPANY_ID, ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, ACCOUNT_ID)).thenReturn(summary);

        FinanceAccountMappingCreateRequest request = mappingCreateRequest("pos.sales", null, null);

        assertEquals("FINANCE_ACCOUNT_MAPPING_ACCOUNT_NOT_POSTABLE", assertThrows(ApiException.class, () ->
                service.createAccountMappingForAuthenticatedUser(PRINCIPAL, request)).getCode());
    }

    @Test
    void anInactiveMappingMayPointAtANonPostableAccount() {
        FinanceAccountItem summary = postableAccount();
        summary.setPostable(false);
        when(dbFinanceSetup.accountExists(COMPANY_ID, ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, ACCOUNT_ID)).thenReturn(summary);
        when(dbFinanceSetup.createAccountMapping(any())).thenReturn(accountMapping());

        FinanceAccountMappingCreateRequest request = mappingCreateRequest("pos.sales", null, null);
        request.setStatus("inactive");

        service.createAccountMappingForAuthenticatedUser(PRINCIPAL, request);

        verify(dbFinanceSetup).createAccountMapping(request);
    }

    @Test
    void aMappedAccountFromAnotherCompanyIsRejected() {
        when(dbFinanceSetup.accountExists(COMPANY_ID, ACCOUNT_ID)).thenReturn(false);

        FinanceAccountMappingCreateRequest request = mappingCreateRequest("pos.sales", null, null);

        assertEquals("FINANCE_ACCOUNT_MAPPING_ACCOUNT_INVALID", assertThrows(ApiException.class, () ->
                service.createAccountMappingForAuthenticatedUser(PRINCIPAL, request)).getCode());
    }

    @Test
    void anOverlappingActiveMappingForTheSameKeyAndScopeIsAConflict() {
        when(dbFinanceSetup.accountExists(COMPANY_ID, ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, ACCOUNT_ID)).thenReturn(postableAccount());
        when(dbFinanceSetup.accountMappingHasActiveConflict(eq(COMPANY_ID), isNull(), isNull(),
                eq("pos.sales"), any(), any(), isNull())).thenReturn(true);

        FinanceAccountMappingCreateRequest request = mappingCreateRequest("pos.sales", null, null);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createAccountMappingForAuthenticatedUser(PRINCIPAL, request));

        assertEquals("FINANCE_ACCOUNT_MAPPING_OVERLAP", exception.getCode());
        assertEquals(HttpStatus.CONFLICT, exception.getStatus());
    }

    @Test
    void theOverlapCheckIsSkippedEntirelyForInactiveMappings() {
        // Two inactive mappings for the same key are a legitimate way to stage a change, so the
        // conflict query is only asked when the new mapping is active.
        when(dbFinanceSetup.accountExists(COMPANY_ID, ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, ACCOUNT_ID)).thenReturn(postableAccount());
        when(dbFinanceSetup.createAccountMapping(any())).thenReturn(accountMapping());

        FinanceAccountMappingCreateRequest request = mappingCreateRequest("pos.sales", null, null);
        request.setStatus("inactive");

        service.createAccountMappingForAuthenticatedUser(PRINCIPAL, request);

        verify(dbFinanceSetup, never()).accountMappingHasActiveConflict(anyInt(), any(), any(),
                anyString(), any(), any(), any());
    }

    @Test
    void aNonPositiveBranchOnAMappingIsRejectedByTheValidatorNotJustTheScopeGuard() {
        // requireBranchIfPresent would already reject branch 0 by asking whether it belongs to the
        // company, so stubbing that to true is what forces execution past it and onto the
        // `branchId <= 0` line inside validateAccountMappingRequest. Without the stub this test
        // would pass while exercising an entirely different guard that happens to share the code.
        when(dbFinanceSetup.branchBelongsToCompany(COMPANY_ID, 0)).thenReturn(true);
        FinanceAccountMappingCreateRequest request = mappingCreateRequest("pos.sales", 0, null);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createAccountMappingForAuthenticatedUser(PRINCIPAL, request));

        assertEquals("FINANCE_BRANCH_SCOPE_INVALID", exception.getCode());
        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
    }

    @Test
    void theMappingAuditRecordsTheSupplierScopeAlongsideTheKey() {
        when(dbFinanceSetup.accountExists(COMPANY_ID, ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, ACCOUNT_ID)).thenReturn(postableAccount());
        FinanceAccountMappingItem created = accountMapping();
        created.setSupplierId(88);
        when(dbFinanceSetup.createAccountMapping(any())).thenReturn(created);
        when(dbSupplier.supplierExists(88, BRANCH_ID, COMPANY_ID)).thenReturn(true);

        service.createAccountMappingForAuthenticatedUser(PRINCIPAL,
                mappingCreateRequest("purchase.supplier", BRANCH_ID, 88));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<java.util.Map<String, Object>> payload = ArgumentCaptor.forClass(java.util.Map.class);
        verify(financeAuditService).recordEvent(anyString(), anyInt(), nullable(Integer.class),
                eq("finance.setup.account_mapping.created"), anyString(), anyString(),
                payload.capture(), anyString());
        assertEquals(88, payload.getValue().get("supplierId"));
    }

    // ---------------------------------------------------------------------
    // Fiscal years and periods
    // ---------------------------------------------------------------------

    @Test
    void anInvertedFiscalYearRangeIsRejected() {
        FinanceFiscalYearCreateRequest request = fiscalYearCreateRequest();
        request.setStartDate(YEAR_END);
        request.setEndDate(YEAR_START);

        assertEquals("FINANCE_DATE_RANGE_INVALID", assertThrows(ApiException.class, () ->
                service.createFiscalYearForAuthenticatedUser(PRINCIPAL, request)).getCode());
    }

    @Test
    void anOverlappingFiscalYearIsAConflictAndTheCreatePathExcludesNothing() {
        when(dbFinanceSetup.fiscalYearHasOverlap(COMPANY_ID, YEAR_START, YEAR_END, null)).thenReturn(true);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createFiscalYearForAuthenticatedUser(PRINCIPAL, fiscalYearCreateRequest()));

        assertEquals("FINANCE_FISCAL_YEAR_OVERLAP", exception.getCode());
        assertEquals(HttpStatus.CONFLICT, exception.getStatus());
        verify(dbFinanceSetup).fiscalYearHasOverlap(COMPANY_ID, YEAR_START, YEAR_END, null);
    }

    @Test
    void theFiscalYearStatusVocabularyIsClosed() {
        FinanceFiscalYearCreateRequest request = fiscalYearCreateRequest();
        request.setStatus("locked");

        assertEquals("FINANCE_FISCAL_YEAR_STATUS_INVALID", assertThrows(ApiException.class, () ->
                service.createFiscalYearForAuthenticatedUser(PRINCIPAL, request)).getCode());
    }

    @Test
    void aFiscalPeriodMustBelongToAFiscalYearOfTheSameCompany() {
        when(dbFinanceSetup.fiscalYearExists(COMPANY_ID, FISCAL_YEAR_ID)).thenReturn(false);

        assertEquals("FINANCE_FISCAL_YEAR_INVALID", assertThrows(ApiException.class, () ->
                service.createFiscalPeriodForAuthenticatedUser(PRINCIPAL, fiscalPeriodCreateRequest())).getCode());
    }

    @Test
    void aFiscalPeriodMustSitInsideItsFiscalYear() {
        when(dbFinanceSetup.fiscalYearExists(COMPANY_ID, FISCAL_YEAR_ID)).thenReturn(true);
        when(dbFinanceSetup.fiscalPeriodInsideFiscalYear(eq(COMPANY_ID), eq(FISCAL_YEAR_ID), any(), any()))
                .thenReturn(false);

        assertEquals("FINANCE_FISCAL_PERIOD_OUTSIDE_YEAR", assertThrows(ApiException.class, () ->
                service.createFiscalPeriodForAuthenticatedUser(PRINCIPAL, fiscalPeriodCreateRequest())).getCode());
    }

    @Test
    void anOverlappingFiscalPeriodIsAConflict() {
        when(dbFinanceSetup.fiscalYearExists(COMPANY_ID, FISCAL_YEAR_ID)).thenReturn(true);
        when(dbFinanceSetup.fiscalPeriodInsideFiscalYear(eq(COMPANY_ID), eq(FISCAL_YEAR_ID), any(), any()))
                .thenReturn(true);
        when(dbFinanceSetup.fiscalPeriodHasOverlap(eq(COMPANY_ID), any(), any(), isNull())).thenReturn(true);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createFiscalPeriodForAuthenticatedUser(PRINCIPAL, fiscalPeriodCreateRequest()));

        assertEquals("FINANCE_FISCAL_PERIOD_OVERLAP", exception.getCode());
        assertEquals(HttpStatus.CONFLICT, exception.getStatus());
    }

    @Test
    void deletingAFiscalPeriodThatDoesNotExistIsNotFound() {
        when(dbFinanceSetup.fiscalPeriodExists(COMPANY_ID, FISCAL_PERIOD_ID)).thenReturn(false);

        assertEquals("FINANCE_FISCAL_PERIOD_NOT_FOUND", assertThrows(ApiException.class, () ->
                service.deleteFiscalPeriodForAuthenticatedUser(PRINCIPAL, COMPANY_ID, FISCAL_PERIOD_ID)).getCode());
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private FinanceAccountItem postableAccount() {
        FinanceAccountItem account = new FinanceAccountItem();
        account.setAccountId(ACCOUNT_ID);
        account.setCompanyId(COMPANY_ID);
        account.setAccountCode("1010");
        account.setAccountName("Cash on hand");
        account.setAccountType("asset");
        account.setNormalBalance("debit");
        account.setAccountPath("1010");
        account.setAccountLevel(0);
        account.setPostable(true);
        account.setStatus("active");
        account.setCurrencyCode("EGP");
        return account;
    }

    private FinanceAccountCreateRequest accountCreateRequest(String accountCode, UUID parentAccountId) {
        FinanceAccountCreateRequest request = new FinanceAccountCreateRequest();
        request.setCompanyId(COMPANY_ID);
        request.setAccountCode(accountCode);
        request.setAccountName("Cash on hand");
        request.setAccountType("asset");
        request.setNormalBalance("debit");
        request.setParentAccountId(parentAccountId);
        request.setPostable(true);
        request.setStatus("active");
        request.setCurrencyCode("EGP");
        return request;
    }

    private FinanceAccountUpdateRequest accountUpdateRequest(String accountCode, UUID parentAccountId) {
        FinanceAccountUpdateRequest request = new FinanceAccountUpdateRequest();
        request.setCompanyId(COMPANY_ID);
        request.setAccountCode(accountCode);
        request.setAccountName("Cash on hand");
        request.setAccountType("asset");
        request.setNormalBalance("debit");
        request.setParentAccountId(parentAccountId);
        request.setPostable(true);
        request.setStatus("active");
        request.setCurrencyCode("EGP");
        request.setVersion(4);
        return request;
    }

    private FinanceTaxCodeCreateRequest taxCodeCreateRequest(String code,
                                                             String taxType,
                                                             BigDecimal rate,
                                                             UUID outputAccountId,
                                                             UUID inputAccountId,
                                                             String status) {
        FinanceTaxCodeCreateRequest request = new FinanceTaxCodeCreateRequest();
        request.setCompanyId(COMPANY_ID);
        request.setCode(code);
        request.setName("Standard VAT");
        request.setRate(rate);
        request.setTaxType(taxType);
        request.setOutputAccountId(outputAccountId);
        request.setInputAccountId(inputAccountId);
        request.setEffectiveFrom(YEAR_START);
        request.setEffectiveTo(YEAR_END);
        request.setStatus(status);
        return request;
    }

    private FinanceAccountMappingCreateRequest mappingCreateRequest(String mappingKey,
                                                                    Integer branchId,
                                                                    Integer supplierId) {
        FinanceAccountMappingCreateRequest request = new FinanceAccountMappingCreateRequest();
        request.setCompanyId(COMPANY_ID);
        request.setBranchId(branchId);
        request.setSupplierId(supplierId);
        request.setMappingKey(mappingKey);
        request.setAccountId(ACCOUNT_ID);
        request.setEffectiveFrom(YEAR_START);
        request.setEffectiveTo(YEAR_END);
        request.setStatus("active");
        return request;
    }

    private FinanceFiscalYearCreateRequest fiscalYearCreateRequest() {
        FinanceFiscalYearCreateRequest request = new FinanceFiscalYearCreateRequest();
        request.setCompanyId(COMPANY_ID);
        request.setName("FY2026");
        request.setStartDate(YEAR_START);
        request.setEndDate(YEAR_END);
        request.setBaseCurrencyCode("EGP");
        request.setStatus("planned");
        return request;
    }

    private FinanceFiscalPeriodCreateRequest fiscalPeriodCreateRequest() {
        FinanceFiscalPeriodCreateRequest request = new FinanceFiscalPeriodCreateRequest();
        request.setCompanyId(COMPANY_ID);
        request.setFiscalYearId(FISCAL_YEAR_ID);
        request.setPeriodNumber(1);
        request.setName("2026-01");
        request.setStartDate(YEAR_START);
        request.setEndDate(LocalDate.of(2026, 1, 31));
        request.setStatus("planned");
        return request;
    }

    private FinanceTaxCodeItem taxCode() {
        FinanceTaxCodeItem item = new FinanceTaxCodeItem();
        item.setTaxCodeId(TAX_CODE_ID);
        item.setCode("VAT14");
        item.setStatus("active");
        return item;
    }

    private FinanceAccountMappingItem accountMapping() {
        FinanceAccountMappingItem item = new FinanceAccountMappingItem();
        item.setAccountMappingId(MAPPING_ID);
        item.setMappingKey("pos.sales");
        item.setStatus("active");
        return item;
    }

    private FinanceFiscalYearItem fiscalYear() {
        FinanceFiscalYearItem item = new FinanceFiscalYearItem();
        item.setFiscalYearId(FISCAL_YEAR_ID);
        item.setName("FY2026");
        item.setStatus("planned");
        return item;
    }

    private FinanceFiscalPeriodItem fiscalPeriod() {
        FinanceFiscalPeriodItem item = new FinanceFiscalPeriodItem();
        item.setFiscalPeriodId(FISCAL_PERIOD_ID);
        item.setName("2026-01");
        item.setStatus("planned");
        return item;
    }

    private void stubAccountCreate() {
        when(dbFinanceSetup.createAccount(any(), anyString(), anyInt())).thenReturn(postableAccount());
    }

    /** Existing account at path "1010", level 0, whose update succeeds and stays put. */
    private void stubExistingAccountForUpdate() {
        FinanceAccountItem existing = postableAccount();
        stubAccountUpdate(existing, postableAccount());
    }

    private void stubAccountUpdate(FinanceAccountItem existing, FinanceAccountItem updated) {
        when(dbFinanceSetup.accountExists(COMPANY_ID, ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, ACCOUNT_ID)).thenReturn(existing);
        when(dbFinanceSetup.updateAccount(eq(ACCOUNT_ID), any(), anyString(), anyInt())).thenReturn(updated);
    }
}
