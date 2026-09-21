package com.example.valueinsoftbackend.Service.finance;

import com.example.valueinsoftbackend.DatabaseRequests.DbFinanceJournal;
import com.example.valueinsoftbackend.DatabaseRequests.DbFinanceSetup;
import com.example.valueinsoftbackend.DatabaseRequests.DbUsers;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Finance.FinanceAccountItem;
import com.example.valueinsoftbackend.Model.Finance.FinanceJournalDetailResponse;
import com.example.valueinsoftbackend.Model.Finance.FinanceJournalEntryItem;
import com.example.valueinsoftbackend.Model.Finance.FinanceJournalLineItem;
import com.example.valueinsoftbackend.Model.Request.Finance.FinanceJournalReversalRequest;
import com.example.valueinsoftbackend.Model.Request.Finance.FinanceManualJournalCreateRequest;
import com.example.valueinsoftbackend.Model.Request.Finance.FinanceManualJournalLineRequest;
import com.example.valueinsoftbackend.Model.Request.Finance.FinanceManualJournalUpdateRequest;
import com.example.valueinsoftbackend.Model.User;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the manual journal lifecycle: draft -> validated -> posted -> reversed.
 *
 * <p>Two things carry most of the weight here. First, every state transition is guarded by an
 * optimistic-lock version predicate whose failure is reported as a single row count of zero, so the
 * tests pin that a lost race throws {@code FINANCE_VERSION_CONFLICT} <em>and</em> that nothing
 * downstream of the conflict runs — account balances must not move and no audit event may claim a
 * posting that did not happen. Second, the ledger integrity rules (balanced, non-zero, header
 * totals agreeing with persisted lines) are re-derived from the database rows at posting time
 * rather than trusted from the draft, and that re-derivation is what stops a tampered or
 * partially-written draft from reaching the ledger.
 */
class FinanceJournalServiceTest {

    private static final String ACTOR = "amina";
    private static final String PRINCIPAL = ACTOR + " : Accountant";
    private static final int ACTOR_USER_ID = 41;
    private static final int COMPANY_ID = 7;
    private static final int BRANCH_ID = 3;

    private static final UUID JOURNAL_ID = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID REVERSAL_JOURNAL_ID = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
    private static final UUID FISCAL_PERIOD_ID = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID DEBIT_ACCOUNT_ID = UUID.fromString("00000000-0000-0000-0000-000000000301");
    private static final UUID CREDIT_ACCOUNT_ID = UUID.fromString("00000000-0000-0000-0000-000000000302");
    private static final UUID COST_CENTER_ID = UUID.fromString("00000000-0000-0000-0000-000000000401");
    private static final UUID TAX_CODE_ID = UUID.fromString("00000000-0000-0000-0000-000000000501");

    private static final LocalDate PERIOD_START = LocalDate.of(2026, 1, 1);
    private static final LocalDate PERIOD_END = LocalDate.of(2026, 1, 31);
    private static final LocalDate POSTING_DATE = LocalDate.of(2026, 1, 15);

    private DbFinanceJournal dbFinanceJournal;
    private DbFinanceSetup dbFinanceSetup;
    private DbUsers dbUsers;
    private AuthorizationService authorizationService;
    private FinanceAuditService financeAuditService;
    private FinanceJournalService service;

    @BeforeEach
    void setUp() {
        dbFinanceJournal = Mockito.mock(DbFinanceJournal.class);
        dbFinanceSetup = Mockito.mock(DbFinanceSetup.class);
        dbUsers = Mockito.mock(DbUsers.class);
        authorizationService = Mockito.mock(AuthorizationService.class);
        financeAuditService = Mockito.mock(FinanceAuditService.class);

        service = new FinanceJournalService(
                dbFinanceJournal,
                dbFinanceSetup,
                dbUsers,
                authorizationService,
                financeAuditService);

        when(dbFinanceSetup.companyExists(COMPANY_ID)).thenReturn(true);
        when(dbFinanceSetup.branchBelongsToCompany(COMPANY_ID, BRANCH_ID)).thenReturn(true);
        when(dbFinanceSetup.fiscalPeriodExists(COMPANY_ID, FISCAL_PERIOD_ID)).thenReturn(true);
        when(dbFinanceJournal.getFiscalPeriodPostingInfo(COMPANY_ID, FISCAL_PERIOD_ID))
                .thenReturn(period("open"));

        when(dbFinanceSetup.accountExists(COMPANY_ID, DEBIT_ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.accountExists(COMPANY_ID, CREDIT_ACCOUNT_ID)).thenReturn(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, DEBIT_ACCOUNT_ID)).thenReturn(postableAccount(DEBIT_ACCOUNT_ID));
        when(dbFinanceSetup.getAccountById(COMPANY_ID, CREDIT_ACCOUNT_ID)).thenReturn(postableAccount(CREDIT_ACCOUNT_ID));

        when(dbUsers.getUser(ACTOR)).thenReturn(actor());
    }

    // ---------------------------------------------------------------------
    // Reading: guard ordering, filter validation, paging bounds
    // ---------------------------------------------------------------------

    @Test
    void listingJournalsRequiresTheFinanceReadCapabilityForTheCompanyAndBranch() {
        when(dbFinanceJournal.getJournals(anyInt(), nullable(Integer.class), nullable(UUID.class),
                nullable(LocalDate.class), nullable(LocalDate.class), nullable(String.class),
                nullable(String.class), nullable(String.class), anyInt(), anyInt()))
                .thenReturn(new ArrayList<>());

        service.getJournalsForAuthenticatedUser(PRINCIPAL, COMPANY_ID, BRANCH_ID, null,
                null, null, null, null, null, null, null);

        verify(authorizationService).assertAuthenticatedCapability(
                PRINCIPAL, COMPANY_ID, BRANCH_ID, "finance.entry.read");
    }

    @Test
    void listingJournalsRejectsABranchBelongingToAnotherCompanyBeforeAuthorizing() {
        when(dbFinanceSetup.branchBelongsToCompany(COMPANY_ID, 99)).thenReturn(false);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.getJournalsForAuthenticatedUser(PRINCIPAL, COMPANY_ID, 99, null,
                        null, null, null, null, null, null, null));

        assertEquals("FINANCE_BRANCH_SCOPE_INVALID", exception.getCode());
        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
        verify(dbFinanceJournal, never()).getJournals(anyInt(), any(), any(), any(), any(),
                any(), any(), any(), anyInt(), anyInt());
    }

    @Test
    void aMissingCompanyIsReportedBeforeTheCapabilityCheckRuns() {
        // Pinned as-is, not endorsed: requireCompany precedes authorizeRead, so a caller with no
        // capability on this company can still tell an existing company (403) from a missing one
        // (404). Reordering is a deliberate decision, so the current order is recorded rather than
        // quietly changed.
        when(dbFinanceSetup.companyExists(404)).thenReturn(false);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.getJournalsForAuthenticatedUser(PRINCIPAL, 404, null, null,
                        null, null, null, null, null, null, null));

        assertEquals("FINANCE_COMPANY_NOT_FOUND", exception.getCode());
        assertEquals(HttpStatus.NOT_FOUND, exception.getStatus());
        verify(authorizationService, never()).assertAuthenticatedCapability(
                anyString(), any(), any(), anyString());
    }

    @Test
    void journalFiltersAreLowercasedAndTrimmedBeforeReachingTheQuery() {
        when(dbFinanceJournal.getJournals(anyInt(), nullable(Integer.class), nullable(UUID.class),
                nullable(LocalDate.class), nullable(LocalDate.class), nullable(String.class),
                nullable(String.class), nullable(String.class), anyInt(), anyInt()))
                .thenReturn(new ArrayList<>());

        service.getJournalsForAuthenticatedUser(PRINCIPAL, COMPANY_ID, null, null, null, null,
                "  POSTED  ", " Sales ", "  MANUAL", null, null);

        verify(dbFinanceJournal).getJournals(COMPANY_ID, null, null, null, null,
                "posted", "sales", "manual", 50, 0);
    }

    @Test
    void anUnknownJournalStatusFilterIsRejectedRatherThanSilentlyMatchingNothing() {
        ApiException exception = assertThrows(ApiException.class, () ->
                service.getJournalsForAuthenticatedUser(PRINCIPAL, COMPANY_ID, null, null, null,
                        null, "approved", null, null, null, null));

        assertEquals("FINANCE_JOURNAL_STATUS_INVALID", exception.getCode());
    }

    @Test
    void anUnknownJournalTypeFilterIsRejected() {
        ApiException exception = assertThrows(ApiException.class, () ->
                service.getJournalsForAuthenticatedUser(PRINCIPAL, COMPANY_ID, null, null, null,
                        null, null, "refund", null, null, null));

        assertEquals("FINANCE_JOURNAL_TYPE_INVALID", exception.getCode());
    }

    @Test
    void anUnknownSourceModuleFilterIsRejected() {
        ApiException exception = assertThrows(ApiException.class, () ->
                service.getJournalsForAuthenticatedUser(PRINCIPAL, COMPANY_ID, null, null, null,
                        null, null, null, "mobile", null, null));

        assertEquals("FINANCE_SOURCE_MODULE_INVALID", exception.getCode());
    }

    @Test
    void aFiscalPeriodFromAnotherCompanyIsRejectedAsAFilter() {
        UUID foreignPeriod = UUID.fromString("00000000-0000-0000-0000-000000000999");
        when(dbFinanceSetup.fiscalPeriodExists(COMPANY_ID, foreignPeriod)).thenReturn(false);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.getJournalsForAuthenticatedUser(PRINCIPAL, COMPANY_ID, null, foreignPeriod,
                        null, null, null, null, null, null, null));

        assertEquals("FINANCE_FISCAL_PERIOD_INVALID", exception.getCode());
    }

    @Test
    void anInvertedDateRangeIsRejected() {
        ApiException exception = assertThrows(ApiException.class, () ->
                service.getJournalsForAuthenticatedUser(PRINCIPAL, COMPANY_ID, null, null,
                        LocalDate.of(2026, 2, 1), LocalDate.of(2026, 1, 1),
                        null, null, null, null, null));

        assertEquals("FINANCE_DATE_RANGE_INVALID", exception.getCode());
    }

    @Test
    void aPageLimitOutsideOneToTwoHundredIsRejectedAtBothEnds() {
        assertEquals("FINANCE_PAGE_LIMIT_INVALID", assertThrows(ApiException.class, () ->
                service.getJournalsForAuthenticatedUser(PRINCIPAL, COMPANY_ID, null, null, null,
                        null, null, null, null, 0, null)).getCode());
        assertEquals("FINANCE_PAGE_LIMIT_INVALID", assertThrows(ApiException.class, () ->
                service.getJournalsForAuthenticatedUser(PRINCIPAL, COMPANY_ID, null, null, null,
                        null, null, null, null, 201, null)).getCode());
    }

    @Test
    void aNegativePageOffsetIsRejected() {
        ApiException exception = assertThrows(ApiException.class, () ->
                service.getJournalsForAuthenticatedUser(PRINCIPAL, COMPANY_ID, null, null, null,
                        null, null, null, null, null, -1));

        assertEquals("FINANCE_PAGE_OFFSET_INVALID", exception.getCode());
    }

    @Test
    void journalDetailIsRefusedForAJournalThatDoesNotExistInThisCompany() {
        when(dbFinanceJournal.journalExists(COMPANY_ID, JOURNAL_ID)).thenReturn(false);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.getJournalDetailForAuthenticatedUser(PRINCIPAL, COMPANY_ID, JOURNAL_ID));

        assertEquals("FINANCE_JOURNAL_NOT_FOUND", exception.getCode());
        assertEquals(HttpStatus.NOT_FOUND, exception.getStatus());
        verify(dbFinanceJournal, never()).getJournalById(anyInt(), any());
    }

    @Test
    void journalDetailReturnsTheHeaderAndItsLinesTogether() {
        FinanceJournalEntryItem journal = postedJournal();
        ArrayList<FinanceJournalLineItem> lines = balancedPersistedLines();
        when(dbFinanceJournal.journalExists(COMPANY_ID, JOURNAL_ID)).thenReturn(true);
        when(dbFinanceJournal.getJournalById(COMPANY_ID, JOURNAL_ID)).thenReturn(journal);
        when(dbFinanceJournal.getJournalLines(COMPANY_ID, JOURNAL_ID)).thenReturn(lines);

        FinanceJournalDetailResponse response =
                service.getJournalDetailForAuthenticatedUser(PRINCIPAL, COMPANY_ID, JOURNAL_ID);

        assertSame(journal, response.getJournal());
        assertSame(lines, response.getLines());
        verify(authorizationService).assertAuthenticatedCapability(
                PRINCIPAL, COMPANY_ID, null, "finance.entry.read");
    }

    // ---------------------------------------------------------------------
    // Create draft
    // ---------------------------------------------------------------------

    @Test
    void creatingADraftRequiresTheCreateCapabilityNotMerelyRead() {
        FinanceManualJournalCreateRequest request = createRequest();
        stubCreatedDraft();

        service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, request);

        verify(authorizationService).assertAuthenticatedCapability(
                PRINCIPAL, COMPANY_ID, BRANCH_ID, "finance.entry.create");
        verify(authorizationService, never()).assertAuthenticatedCapability(
                anyString(), any(), any(), eq("finance.entry.read"));
    }

    @Test
    void aDeniedCreateCapabilityStopsTheDraftBeforeAnyWrite() {
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "denied"))
                .when(authorizationService).assertAuthenticatedCapability(
                        PRINCIPAL, COMPANY_ID, BRANCH_ID, "finance.entry.create");

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, createRequest()));

        assertEquals("CAPABILITY_DENIED", exception.getCode());
        verify(dbFinanceJournal, never()).createManualDraftJournal(any(), anyString(), any(), any());
    }

    @Test
    void aDraftCarriesAPlaceholderNumberAndNeverConsumesTheManualJournalSequence() {
        // A real MJ- number is allocated only at posting. If drafts drew from the sequence,
        // abandoned drafts would leave permanent gaps in an audit-visible numbering.
        stubCreatedDraft();

        service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, createRequest());

        ArgumentCaptor<String> number = ArgumentCaptor.forClass(String.class);
        verify(dbFinanceJournal).createManualDraftJournal(any(), number.capture(), any(), any());
        assertTrue(number.getValue().startsWith("DRAFT-"),
                "expected a DRAFT- placeholder, got " + number.getValue());
        verify(dbFinanceJournal, never()).allocateManualJournalNumber(anyInt());
    }

    @Test
    void draftTotalsAreDerivedFromTheLinesRatherThanTakenFromTheRequest() {
        FinanceManualJournalCreateRequest request = createRequest();
        request.setLines(lines(
                debitLine(DEBIT_ACCOUNT_ID, "250.0000"),
                debitLine(DEBIT_ACCOUNT_ID, "350.0000"),
                creditLine(CREDIT_ACCOUNT_ID, "600.0000")));
        stubCreatedDraft();

        service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, request);

        ArgumentCaptor<BigDecimal> debit = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<BigDecimal> credit = ArgumentCaptor.forClass(BigDecimal.class);
        verify(dbFinanceJournal).createManualDraftJournal(
                eq(request), anyString(), debit.capture(), credit.capture());
        assertEquals(0, debit.getValue().compareTo(new BigDecimal("600")));
        assertEquals(0, credit.getValue().compareTo(new BigDecimal("600")));
    }

    @Test
    void aSingleLineJournalIsRejected() {
        FinanceManualJournalCreateRequest request = createRequest();
        request.setLines(lines(debitLine(DEBIT_ACCOUNT_ID, "600.0000")));

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, request));

        assertEquals("FINANCE_JOURNAL_LINES_INVALID", exception.getCode());
    }

    @Test
    void aBlankDescriptionIsRejected() {
        FinanceManualJournalCreateRequest request = createRequest();
        request.setDescription("   ");

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, request));

        assertEquals("FINANCE_JOURNAL_DESCRIPTION_REQUIRED", exception.getCode());
    }

    @Test
    void aLowercaseCurrencyCodeIsRejectedRatherThanNormalized() {
        FinanceManualJournalCreateRequest request = createRequest();
        request.setCurrencyCode("egp");

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, request));

        assertEquals("FINANCE_CURRENCY_INVALID", exception.getCode());
    }

    @Test
    void aNonPositiveExchangeRateIsRejected() {
        FinanceManualJournalCreateRequest request = createRequest();
        request.setExchangeRate(BigDecimal.ZERO);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, request));

        assertEquals("FINANCE_EXCHANGE_RATE_INVALID", exception.getCode());
    }

    @Test
    void anUnbalancedDraftIsRejected() {
        FinanceManualJournalCreateRequest request = createRequest();
        request.setLines(lines(
                debitLine(DEBIT_ACCOUNT_ID, "600.0000"),
                creditLine(CREDIT_ACCOUNT_ID, "599.0000")));

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, request));

        assertEquals("FINANCE_JOURNAL_UNBALANCED", exception.getCode());
    }

    @Test
    void aBalancedButZeroValueDraftIsRejected() {
        // Zero debits equal zero credits, so a balance check alone would let this through.
        FinanceManualJournalCreateRequest request = createRequest();
        request.setLines(lines(
                debitLine(DEBIT_ACCOUNT_ID, "0.0000"),
                creditLine(CREDIT_ACCOUNT_ID, "0.0000")));

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, request));

        assertEquals("FINANCE_JOURNAL_UNBALANCED", exception.getCode());
    }

    @Test
    void aLineCarryingBothADebitAndACreditIsRejected() {
        FinanceManualJournalCreateRequest request = createRequest();
        FinanceManualJournalLineRequest both = new FinanceManualJournalLineRequest();
        both.setAccountId(DEBIT_ACCOUNT_ID);
        both.setDebitAmount(new BigDecimal("300.0000"));
        both.setCreditAmount(new BigDecimal("300.0000"));
        // Keep totals balanced so this isolates the invalid line, rather than total validation.
        request.setLines(lines(both, debitLine(DEBIT_ACCOUNT_ID, "300.0000"),
                creditLine(CREDIT_ACCOUNT_ID, "300.0000")));

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, request));

        assertEquals("FINANCE_JOURNAL_LINE_AMOUNT_INVALID", exception.getCode());
    }

    @Test
    void aLineWithNeitherADebitNorACreditIsRejected() {
        FinanceManualJournalCreateRequest request = createRequest();
        FinanceManualJournalLineRequest empty = new FinanceManualJournalLineRequest();
        empty.setAccountId(DEBIT_ACCOUNT_ID);
        empty.setDebitAmount(BigDecimal.ZERO);
        empty.setCreditAmount(BigDecimal.ZERO);
        request.setLines(lines(
                debitLine(DEBIT_ACCOUNT_ID, "600.0000"),
                creditLine(CREDIT_ACCOUNT_ID, "600.0000"),
                empty));

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, request));

        assertEquals("FINANCE_JOURNAL_LINE_AMOUNT_INVALID", exception.getCode());
    }

    @Test
    void anAccountFromAnotherCompanyIsRejectedOnALine() {
        UUID foreignAccount = UUID.fromString("00000000-0000-0000-0000-000000000888");
        when(dbFinanceSetup.accountExists(COMPANY_ID, foreignAccount)).thenReturn(false);
        FinanceManualJournalCreateRequest request = createRequest();
        request.setLines(lines(
                debitLine(foreignAccount, "600.0000"),
                creditLine(CREDIT_ACCOUNT_ID, "600.0000")));

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, request));

        assertEquals("FINANCE_JOURNAL_ACCOUNT_INVALID", exception.getCode());
    }

    @Test
    void aNonPostableAccountIsRejectedOnALine() {
        FinanceAccountItem summaryAccount = postableAccount(DEBIT_ACCOUNT_ID);
        summaryAccount.setPostable(false);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, DEBIT_ACCOUNT_ID)).thenReturn(summaryAccount);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, createRequest()));

        assertEquals("FINANCE_JOURNAL_ACCOUNT_NOT_POSTABLE", exception.getCode());
    }

    @Test
    void aPostableButArchivedAccountIsAlsoRejected() {
        // Both halves of the guard matter: postable alone is not enough if the account is retired.
        FinanceAccountItem archived = postableAccount(DEBIT_ACCOUNT_ID);
        archived.setStatus("archived");
        when(dbFinanceSetup.getAccountById(COMPANY_ID, DEBIT_ACCOUNT_ID)).thenReturn(archived);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, createRequest()));

        assertEquals("FINANCE_JOURNAL_ACCOUNT_NOT_POSTABLE", exception.getCode());
    }

    @Test
    void anAccountRequiringABranchIsRejectedWhenNeitherLineNorHeaderCarriesOne() {
        FinanceAccountItem branchBound = postableAccount(DEBIT_ACCOUNT_ID);
        branchBound.setRequiresBranch(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, DEBIT_ACCOUNT_ID)).thenReturn(branchBound);
        FinanceManualJournalCreateRequest request = createRequest();
        request.setBranchId(null);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, request));

        assertEquals("FINANCE_JOURNAL_BRANCH_REQUIRED", exception.getCode());
    }

    @Test
    void anAccountRequiringABranchIsSatisfiedByTheHeaderBranchAlone() {
        FinanceAccountItem branchBound = postableAccount(DEBIT_ACCOUNT_ID);
        branchBound.setRequiresBranch(true);
        when(dbFinanceSetup.getAccountById(COMPANY_ID, DEBIT_ACCOUNT_ID)).thenReturn(branchBound);
        stubCreatedDraft();

        service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, createRequest());

        verify(dbFinanceJournal).createManualDraftJournal(any(), anyString(), any(), any());
    }

    @Test
    void aLineBranchFromAnotherCompanyIsRejected() {
        when(dbFinanceSetup.branchBelongsToCompany(COMPANY_ID, 99)).thenReturn(false);
        FinanceManualJournalLineRequest foreignBranchLine = debitLine(DEBIT_ACCOUNT_ID, "600.0000");
        foreignBranchLine.setBranchId(99);
        FinanceManualJournalCreateRequest request = createRequest();
        request.setLines(lines(foreignBranchLine, creditLine(CREDIT_ACCOUNT_ID, "600.0000")));

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, request));

        assertEquals("FINANCE_BRANCH_SCOPE_INVALID", exception.getCode());
    }

    @Test
    void aCostCenterFromAnotherCompanyIsRejected() {
        when(dbFinanceJournal.costCenterExists(COMPANY_ID, COST_CENTER_ID)).thenReturn(false);
        FinanceManualJournalLineRequest line = debitLine(DEBIT_ACCOUNT_ID, "600.0000");
        line.setCostCenterId(COST_CENTER_ID);
        FinanceManualJournalCreateRequest request = createRequest();
        request.setLines(lines(line, creditLine(CREDIT_ACCOUNT_ID, "600.0000")));

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, request));

        assertEquals("FINANCE_JOURNAL_COST_CENTER_INVALID", exception.getCode());
    }

    @Test
    void aTaxCodeFromAnotherCompanyIsRejected() {
        when(dbFinanceJournal.taxCodeExists(COMPANY_ID, TAX_CODE_ID)).thenReturn(false);
        FinanceManualJournalLineRequest line = debitLine(DEBIT_ACCOUNT_ID, "600.0000");
        line.setTaxCodeId(TAX_CODE_ID);
        FinanceManualJournalCreateRequest request = createRequest();
        request.setLines(lines(line, creditLine(CREDIT_ACCOUNT_ID, "600.0000")));

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, request));

        assertEquals("FINANCE_JOURNAL_TAX_CODE_INVALID", exception.getCode());
    }

    // ---------------------------------------------------------------------
    // Fiscal period rules
    // ---------------------------------------------------------------------

    @Test
    void aPostingDateOutsideTheSelectedPeriodIsRejected() {
        FinanceManualJournalCreateRequest request = createRequest();
        request.setPostingDate(PERIOD_END.plusDays(1));

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, request));

        assertEquals("FINANCE_POSTING_DATE_OUTSIDE_PERIOD", exception.getCode());
    }

    @Test
    void thePeriodBoundaryDatesThemselvesAreInsideThePeriod() {
        // isBefore/isAfter make the range inclusive. A rewrite to a half-open comparison would
        // reject the last day of every period, which is exactly when month-end journals are cut.
        stubCreatedDraft();

        FinanceManualJournalCreateRequest first = createRequest();
        first.setPostingDate(PERIOD_START);
        service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, first);

        FinanceManualJournalCreateRequest last = createRequest();
        last.setPostingDate(PERIOD_END);
        service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, last);

        verify(dbFinanceJournal, Mockito.times(2))
                .createManualDraftJournal(any(), anyString(), any(), any());
    }

    @Test
    void aSoftLockedPeriodStillAcceptsManualJournals() {
        when(dbFinanceJournal.getFiscalPeriodPostingInfo(COMPANY_ID, FISCAL_PERIOD_ID))
                .thenReturn(period("soft_locked"));
        stubCreatedDraft();

        service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, createRequest());

        verify(dbFinanceJournal).createManualDraftJournal(any(), anyString(), any(), any());
    }

    @Test
    void aClosedPeriodIsRefusedWithAConflict() {
        when(dbFinanceJournal.getFiscalPeriodPostingInfo(COMPANY_ID, FISCAL_PERIOD_ID))
                .thenReturn(period("closed"));

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, createRequest()));

        assertEquals("FINANCE_PERIOD_NOT_OPEN", exception.getCode());
        assertEquals(HttpStatus.CONFLICT, exception.getStatus());
    }

    @Test
    void aHardLockedPeriodIsRefused() {
        when(dbFinanceJournal.getFiscalPeriodPostingInfo(COMPANY_ID, FISCAL_PERIOD_ID))
                .thenReturn(period("hard_locked"));

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createManualDraftJournalForAuthenticatedUser(PRINCIPAL, createRequest()));

        assertEquals("FINANCE_PERIOD_NOT_OPEN", exception.getCode());
    }

    // ---------------------------------------------------------------------
    // Update and void: editability and the version predicate
    // ---------------------------------------------------------------------

    @Test
    void onlyManualDraftsAreEditable() {
        FinanceJournalEntryItem posted = draftJournal();
        posted.setStatus("posted");
        stubExistingJournal(posted);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.updateManualDraftJournalForAuthenticatedUser(PRINCIPAL, JOURNAL_ID, updateRequest()));

        assertEquals("FINANCE_JOURNAL_NOT_EDITABLE", exception.getCode());
        assertEquals(HttpStatus.CONFLICT, exception.getStatus());
    }

    @Test
    void aSystemGeneratedDraftIsNotEditableThroughTheManualWorkflow() {
        // Status alone is not the gate: a POS-sourced draft is still off limits here.
        FinanceJournalEntryItem posSourced = draftJournal();
        posSourced.setSourceModule("pos");
        stubExistingJournal(posSourced);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.updateManualDraftJournalForAuthenticatedUser(PRINCIPAL, JOURNAL_ID, updateRequest()));

        assertEquals("FINANCE_JOURNAL_NOT_EDITABLE", exception.getCode());
    }

    @Test
    void updatingADraftRequiresTheEditCapability() {
        stubExistingJournal(draftJournal());
        when(dbFinanceJournal.updateManualDraftJournal(eq(JOURNAL_ID), any(), any(), any()))
                .thenReturn(draftJournal());
        when(dbFinanceJournal.getJournalLines(COMPANY_ID, JOURNAL_ID)).thenReturn(balancedPersistedLines());

        service.updateManualDraftJournalForAuthenticatedUser(PRINCIPAL, JOURNAL_ID, updateRequest());

        verify(authorizationService).assertAuthenticatedCapability(
                PRINCIPAL, COMPANY_ID, BRANCH_ID, "finance.entry.edit");
    }

    @Test
    void aLostUpdateRaceOnADraftIsReportedAsAVersionConflict() {
        stubExistingJournal(draftJournal());
        when(dbFinanceJournal.updateManualDraftJournal(eq(JOURNAL_ID), any(), any(), any()))
                .thenReturn(null);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.updateManualDraftJournalForAuthenticatedUser(PRINCIPAL, JOURNAL_ID, updateRequest()));

        assertEquals("FINANCE_VERSION_CONFLICT", exception.getCode());
        assertEquals(HttpStatus.CONFLICT, exception.getStatus());
    }

    @Test
    void voidingADraftPassesTheCallersVersionToTheDatabasePredicate() {
        stubExistingJournal(draftJournal());
        when(dbFinanceJournal.voidManualDraftJournal(COMPANY_ID, JOURNAL_ID, 4)).thenReturn(1);
        when(dbFinanceJournal.getJournalById(COMPANY_ID, JOURNAL_ID)).thenReturn(draftJournal());
        when(dbFinanceJournal.getJournalLines(COMPANY_ID, JOURNAL_ID)).thenReturn(balancedPersistedLines());

        service.voidManualDraftJournalForAuthenticatedUser(PRINCIPAL, COMPANY_ID, JOURNAL_ID, 4);

        verify(dbFinanceJournal).voidManualDraftJournal(COMPANY_ID, JOURNAL_ID, 4);
    }

    @Test
    void aLostVoidRaceIsReportedAsAVersionConflict() {
        stubExistingJournal(draftJournal());
        when(dbFinanceJournal.voidManualDraftJournal(COMPANY_ID, JOURNAL_ID, 4)).thenReturn(0);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.voidManualDraftJournalForAuthenticatedUser(PRINCIPAL, COMPANY_ID, JOURNAL_ID, 4));

        assertEquals("FINANCE_VERSION_CONFLICT", exception.getCode());
    }

    // ---------------------------------------------------------------------
    // Validate: the persisted lines are re-derived, not trusted
    // ---------------------------------------------------------------------

    @Test
    void validatingADraftReDerivesTotalsFromThePersistedLinesAndRefusesAHeaderMismatch() {
        // The single most important guard in the class: the draft header claims 600/600 while the
        // rows say 500/500. Trusting the header would post a journal whose lines do not add up.
        FinanceJournalEntryItem journal = draftJournal();
        journal.setTotalDebit(new BigDecimal("600.0000"));
        journal.setTotalCredit(new BigDecimal("600.0000"));
        stubExistingJournal(journal);
        when(dbFinanceJournal.getJournalLines(COMPANY_ID, JOURNAL_ID))
                .thenReturn(persistedLines("500.0000", "500.0000"));

        ApiException exception = assertThrows(ApiException.class, () ->
                service.validateManualDraftJournalForAuthenticatedUser(PRINCIPAL, COMPANY_ID, JOURNAL_ID, 4));

        assertEquals("FINANCE_JOURNAL_TOTAL_MISMATCH", exception.getCode());
        assertEquals(HttpStatus.CONFLICT, exception.getStatus());
        verify(dbFinanceJournal, never()).validateManualDraftJournal(anyInt(), any(), anyInt());
    }

    @Test
    void validatingRefusesADraftWhosePersistedLinesDoNotBalance() {
        FinanceJournalEntryItem journal = draftJournal();
        stubExistingJournal(journal);
        when(dbFinanceJournal.getJournalLines(COMPANY_ID, JOURNAL_ID))
                .thenReturn(persistedLines("600.0000", "500.0000"));

        ApiException exception = assertThrows(ApiException.class, () ->
                service.validateManualDraftJournalForAuthenticatedUser(PRINCIPAL, COMPANY_ID, JOURNAL_ID, 4));

        assertEquals("FINANCE_JOURNAL_UNBALANCED", exception.getCode());
    }

    @Test
    void validatingRefusesADraftLeftWithASingleLine() {
        stubExistingJournal(draftJournal());
        ArrayList<FinanceJournalLineItem> single = new ArrayList<>();
        single.add(persistedLine(DEBIT_ACCOUNT_ID, "600.0000", null));
        when(dbFinanceJournal.getJournalLines(COMPANY_ID, JOURNAL_ID)).thenReturn(single);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.validateManualDraftJournalForAuthenticatedUser(PRINCIPAL, COMPANY_ID, JOURNAL_ID, 4));

        assertEquals("FINANCE_JOURNAL_LINES_INVALID", exception.getCode());
    }

    @Test
    void validatingReChecksThePeriodSoADraftCannotSurviveIntoAClosedPeriod() {
        // The draft passed the period check when it was written; the period has closed since.
        stubExistingJournal(draftJournal());
        when(dbFinanceJournal.getJournalLines(COMPANY_ID, JOURNAL_ID)).thenReturn(balancedPersistedLines());
        when(dbFinanceJournal.getFiscalPeriodPostingInfo(COMPANY_ID, FISCAL_PERIOD_ID))
                .thenReturn(period("closed"));

        ApiException exception = assertThrows(ApiException.class, () ->
                service.validateManualDraftJournalForAuthenticatedUser(PRINCIPAL, COMPANY_ID, JOURNAL_ID, 4));

        assertEquals("FINANCE_PERIOD_NOT_OPEN", exception.getCode());
    }

    @Test
    void aLostValidateRaceIsReportedAsAVersionConflict() {
        stubExistingJournal(draftJournal());
        when(dbFinanceJournal.getJournalLines(COMPANY_ID, JOURNAL_ID)).thenReturn(balancedPersistedLines());
        when(dbFinanceJournal.validateManualDraftJournal(COMPANY_ID, JOURNAL_ID, 4)).thenReturn(0);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.validateManualDraftJournalForAuthenticatedUser(PRINCIPAL, COMPANY_ID, JOURNAL_ID, 4));

        assertEquals("FINANCE_VERSION_CONFLICT", exception.getCode());
    }

    // ---------------------------------------------------------------------
    // Post: the ledger boundary
    // ---------------------------------------------------------------------

    @Test
    void postingAllocatesARealJournalNumberAppliesBalancesAndAuditsUnderTheSameActor() {
        FinanceJournalEntryItem validated = validatedJournal();
        stubExistingJournal(validated);
        when(dbFinanceJournal.getJournalLines(COMPANY_ID, JOURNAL_ID)).thenReturn(balancedPersistedLines());
        when(dbFinanceJournal.allocateManualJournalNumber(COMPANY_ID)).thenReturn("MJ-000019");
        when(dbFinanceJournal.postValidatedManualJournal(COMPANY_ID, JOURNAL_ID, 4, "MJ-000019", ACTOR_USER_ID))
                .thenReturn(1);
        when(dbFinanceJournal.getJournalById(COMPANY_ID, JOURNAL_ID))
                .thenReturn(validated, postedJournal());

        FinanceJournalDetailResponse response =
                service.postValidatedManualJournalForAuthenticatedUser(PRINCIPAL, COMPANY_ID, JOURNAL_ID, 4);

        assertNotNull(response.getJournal());
        verify(dbFinanceJournal).postValidatedManualJournal(
                COMPANY_ID, JOURNAL_ID, 4, "MJ-000019", ACTOR_USER_ID);
        verify(dbFinanceJournal).applyPostedJournalToAccountBalances(
                COMPANY_ID, JOURNAL_ID, ACTOR_USER_ID);
        verify(financeAuditService).recordEvent(
                eq(PRINCIPAL), eq(COMPANY_ID), eq(BRANCH_ID), eq("finance.journal.posted"),
                eq("finance_journal_entry"), eq(JOURNAL_ID.toString()), any(), anyString());
    }

    @Test
    void thePostedAuditPayloadCarriesTheNumberTotalsAndLineCountThatWereActuallyWritten() {
        FinanceJournalEntryItem validated = validatedJournal();
        stubExistingJournal(validated);
        when(dbFinanceJournal.getJournalLines(COMPANY_ID, JOURNAL_ID)).thenReturn(balancedPersistedLines());
        when(dbFinanceJournal.allocateManualJournalNumber(COMPANY_ID)).thenReturn("MJ-000019");
        when(dbFinanceJournal.postValidatedManualJournal(anyInt(), any(), anyInt(), anyString(), anyInt()))
                .thenReturn(1);
        when(dbFinanceJournal.getJournalById(COMPANY_ID, JOURNAL_ID))
                .thenReturn(validated, postedJournal());

        service.postValidatedManualJournalForAuthenticatedUser(PRINCIPAL, COMPANY_ID, JOURNAL_ID, 4);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(financeAuditService).recordEvent(anyString(), anyInt(), any(), anyString(),
                anyString(), anyString(), payload.capture(), anyString());
        assertEquals("MJ-000019", payload.getValue().get("journalNumber"));
        assertEquals(2, payload.getValue().get("lineCount"));
        assertEquals("EGP", payload.getValue().get("currencyCode"));
    }

    @Test
    void onlyValidatedManualJournalsCanBePosted() {
        stubExistingJournal(draftJournal());

        ApiException exception = assertThrows(ApiException.class, () ->
                service.postValidatedManualJournalForAuthenticatedUser(PRINCIPAL, COMPANY_ID, JOURNAL_ID, 4));

        assertEquals("FINANCE_JOURNAL_NOT_POSTABLE", exception.getCode());
        verify(dbFinanceJournal, never()).allocateManualJournalNumber(anyInt());
    }

    @Test
    void aJournalAlreadyCarryingPostingMetadataIsRefused() {
        FinanceJournalEntryItem stale = validatedJournal();
        stale.setPostedAt(Instant.parse("2026-01-20T10:15:30Z"));
        stubExistingJournal(stale);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.postValidatedManualJournalForAuthenticatedUser(PRINCIPAL, COMPANY_ID, JOURNAL_ID, 4));

        assertEquals("FINANCE_JOURNAL_ALREADY_POSTED", exception.getCode());
    }

    @Test
    void aLostPostingRaceLeavesAccountBalancesUntouchedAndWritesNoAuditEvent() {
        // The load-bearing assertion for the transaction boundary: if the row count check ran after
        // the balance update, a lost race would still have moved the ledger.
        FinanceJournalEntryItem validated = validatedJournal();
        stubExistingJournal(validated);
        when(dbFinanceJournal.getJournalLines(COMPANY_ID, JOURNAL_ID)).thenReturn(balancedPersistedLines());
        when(dbFinanceJournal.allocateManualJournalNumber(COMPANY_ID)).thenReturn("MJ-000019");
        when(dbFinanceJournal.postValidatedManualJournal(anyInt(), any(), anyInt(), anyString(), anyInt()))
                .thenReturn(0);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.postValidatedManualJournalForAuthenticatedUser(PRINCIPAL, COMPANY_ID, JOURNAL_ID, 4));

        assertEquals("FINANCE_VERSION_CONFLICT", exception.getCode());
        verify(dbFinanceJournal, never()).applyPostedJournalToAccountBalances(anyInt(), any(), anyInt());
        verify(financeAuditService, never()).recordEvent(anyString(), anyInt(), any(), anyString(),
                anyString(), anyString(), any(), anyString());
    }

    @Test
    void postingResolvesTheActorFromTheBaseUserNameWhileAuthorizingOnTheFullPrincipal() {
        // The principal arrives as "name : role". Authorization consumes it whole; the user lookup
        // must not, or every posting would fail to resolve an actor.
        FinanceJournalEntryItem validated = validatedJournal();
        stubExistingJournal(validated);
        when(dbFinanceJournal.getJournalLines(COMPANY_ID, JOURNAL_ID)).thenReturn(balancedPersistedLines());
        when(dbFinanceJournal.allocateManualJournalNumber(COMPANY_ID)).thenReturn("MJ-000019");
        when(dbFinanceJournal.postValidatedManualJournal(anyInt(), any(), anyInt(), anyString(), anyInt()))
                .thenReturn(1);
        when(dbFinanceJournal.getJournalById(COMPANY_ID, JOURNAL_ID))
                .thenReturn(validated, postedJournal());

        service.postValidatedManualJournalForAuthenticatedUser(PRINCIPAL, COMPANY_ID, JOURNAL_ID, 4);

        verify(dbUsers).getUser(ACTOR);
        verify(authorizationService).assertAuthenticatedCapability(
                PRINCIPAL, COMPANY_ID, null, "finance.entry.edit");
    }

    @Test
    void postingFailsClosedWhenThePrincipalResolvesToNoUser() {
        when(dbUsers.getUser(ACTOR)).thenReturn(null);
        stubExistingJournal(validatedJournal());

        ApiException exception = assertThrows(ApiException.class, () ->
                service.postValidatedManualJournalForAuthenticatedUser(PRINCIPAL, COMPANY_ID, JOURNAL_ID, 4));

        assertEquals("USER_NOT_FOUND", exception.getCode());
        verify(dbFinanceJournal, never()).allocateManualJournalNumber(anyInt());
    }

    @Test
    void postingIsGatedOnEditRatherThanADedicatedPostingCapability() {
        // Recorded, not endorsed. There is no finance.entry.post: whoever may edit a draft may also
        // move it into the ledger, so the four-eyes separation the draft/validated/posted states
        // suggest is not enforced by capabilities. Changing that is a product decision.
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "denied"))
                .when(authorizationService).assertAuthenticatedCapability(
                        PRINCIPAL, COMPANY_ID, null, "finance.entry.edit");

        assertEquals("CAPABILITY_DENIED", assertThrows(ApiException.class, () ->
                service.postValidatedManualJournalForAuthenticatedUser(PRINCIPAL, COMPANY_ID, JOURNAL_ID, 4))
                .getCode());

        verify(dbFinanceJournal, never()).allocateManualJournalNumber(anyInt());
        verify(dbUsers, never()).getUser(anyString());
    }

    // ---------------------------------------------------------------------
    // Reverse
    // ---------------------------------------------------------------------

    @Test
    void reversingAPostedJournalWritesTheReversalMarksTheOriginalAndAppliesBalancesToTheReversal() {
        FinanceJournalEntryItem original = postedJournal();
        stubExistingJournal(original);
        when(dbFinanceJournal.getJournalLines(COMPANY_ID, JOURNAL_ID)).thenReturn(balancedPersistedLines());
        when(dbFinanceJournal.journalHasReversal(COMPANY_ID, JOURNAL_ID)).thenReturn(false);
        when(dbFinanceJournal.allocateManualReversalJournalNumber(COMPANY_ID)).thenReturn("RJ-000004");
        when(dbFinanceJournal.createPostedManualReversalJournal(eq(original), eq("RJ-000004"),
                eq(POSTING_DATE), eq(FISCAL_PERIOD_ID), eq("duplicate entry"), eq(ACTOR_USER_ID)))
                .thenReturn(REVERSAL_JOURNAL_ID);
        when(dbFinanceJournal.markOriginalJournalReversed(COMPANY_ID, JOURNAL_ID, REVERSAL_JOURNAL_ID, 6))
                .thenReturn(1);
        when(dbFinanceJournal.getJournalById(COMPANY_ID, REVERSAL_JOURNAL_ID)).thenReturn(reversalJournal());
        when(dbFinanceJournal.getJournalLines(COMPANY_ID, REVERSAL_JOURNAL_ID)).thenReturn(balancedPersistedLines());

        FinanceJournalDetailResponse response =
                service.reversePostedManualJournalForAuthenticatedUser(PRINCIPAL, JOURNAL_ID, reversalRequest());

        assertEquals(REVERSAL_JOURNAL_ID, response.getJournal().getJournalEntryId());
        verify(dbFinanceJournal).markOriginalJournalReversed(
                COMPANY_ID, JOURNAL_ID, REVERSAL_JOURNAL_ID, 6);
        verify(dbFinanceJournal).applyPostedJournalToAccountBalances(
                COMPANY_ID, REVERSAL_JOURNAL_ID, ACTOR_USER_ID);
        verify(dbFinanceJournal, never()).applyPostedJournalToAccountBalances(
                COMPANY_ID, JOURNAL_ID, ACTOR_USER_ID);
        verify(financeAuditService).recordEvent(
                eq(PRINCIPAL), eq(COMPANY_ID), eq(BRANCH_ID), eq("finance.journal.reversed"),
                eq("finance_journal_entry"), eq(JOURNAL_ID.toString()), any(), eq("duplicate entry"));
    }

    @Test
    void aLostReversalRaceLeavesTheLedgerUnmovedEvenThoughTheReversalRowWasAlreadyInserted() {
        // createPostedManualReversalJournal has already run when the version predicate fails, so
        // correctness here rests entirely on @Transactional rolling that insert back. What the
        // service must not do is apply the reversal to account balances or audit it as done.
        FinanceJournalEntryItem original = postedJournal();
        stubExistingJournal(original);
        when(dbFinanceJournal.getJournalLines(COMPANY_ID, JOURNAL_ID)).thenReturn(balancedPersistedLines());
        when(dbFinanceJournal.allocateManualReversalJournalNumber(COMPANY_ID)).thenReturn("RJ-000004");
        when(dbFinanceJournal.createPostedManualReversalJournal(any(), anyString(), any(), any(),
                anyString(), anyInt())).thenReturn(REVERSAL_JOURNAL_ID);
        when(dbFinanceJournal.markOriginalJournalReversed(anyInt(), any(), any(), anyInt()))
                .thenReturn(0);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.reversePostedManualJournalForAuthenticatedUser(PRINCIPAL, JOURNAL_ID, reversalRequest()));

        assertEquals("FINANCE_VERSION_CONFLICT", exception.getCode());
        verify(dbFinanceJournal, never()).applyPostedJournalToAccountBalances(anyInt(), any(), anyInt());
        verify(financeAuditService, never()).recordEvent(anyString(), anyInt(), any(), anyString(),
                anyString(), anyString(), any(), anyString());
    }

    @Test
    void onlyPostedManualJournalsCanBeReversed() {
        stubExistingJournal(validatedJournal());

        ApiException exception = assertThrows(ApiException.class, () ->
                service.reversePostedManualJournalForAuthenticatedUser(PRINCIPAL, JOURNAL_ID, reversalRequest()));

        assertEquals("FINANCE_JOURNAL_NOT_REVERSIBLE", exception.getCode());
    }

    @Test
    void aReversalJournalCannotItselfBeReversed() {
        FinanceJournalEntryItem chained = postedJournal();
        chained.setReversalOfJournalId(UUID.fromString("00000000-0000-0000-0000-0000000000b9"));
        stubExistingJournal(chained);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.reversePostedManualJournalForAuthenticatedUser(PRINCIPAL, JOURNAL_ID, reversalRequest()));

        assertEquals("FINANCE_REVERSAL_OF_REVERSAL_BLOCKED", exception.getCode());
    }

    @Test
    void anAlreadyReversedJournalIsRefusedByItsBackPointer() {
        FinanceJournalEntryItem reversed = postedJournal();
        reversed.setReversedByJournalId(REVERSAL_JOURNAL_ID);
        stubExistingJournal(reversed);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.reversePostedManualJournalForAuthenticatedUser(PRINCIPAL, JOURNAL_ID, reversalRequest()));

        assertEquals("FINANCE_JOURNAL_ALREADY_REVERSED", exception.getCode());
    }

    @Test
    void anAlreadyReversedJournalIsAlsoRefusedWhenOnlyTheReversalRowExists() {
        // Second, independent mechanism for the same guard: the original's back pointer may be
        // unset while a reversal row already references it. Both paths must refuse.
        stubExistingJournal(postedJournal());
        when(dbFinanceJournal.journalHasReversal(COMPANY_ID, JOURNAL_ID)).thenReturn(true);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.reversePostedManualJournalForAuthenticatedUser(PRINCIPAL, JOURNAL_ID, reversalRequest()));

        assertEquals("FINANCE_JOURNAL_ALREADY_REVERSED", exception.getCode());
        verify(dbFinanceJournal, never()).createPostedManualReversalJournal(
                any(), anyString(), any(), any(), anyString(), anyInt());
    }

    @Test
    void aReversalWithoutAReasonIsRefused() {
        stubExistingJournal(postedJournal());
        FinanceJournalReversalRequest request = reversalRequest();
        request.setReason("   ");

        ApiException exception = assertThrows(ApiException.class, () ->
                service.reversePostedManualJournalForAuthenticatedUser(PRINCIPAL, JOURNAL_ID, request));

        assertEquals("FINANCE_REVERSAL_REASON_REQUIRED", exception.getCode());
        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
    }

    @Test
    void aReversalIntoAClosedPeriodIsRefused() {
        stubExistingJournal(postedJournal());
        when(dbFinanceJournal.getFiscalPeriodPostingInfo(COMPANY_ID, FISCAL_PERIOD_ID))
                .thenReturn(period("closed"));

        ApiException exception = assertThrows(ApiException.class, () ->
                service.reversePostedManualJournalForAuthenticatedUser(PRINCIPAL, JOURNAL_ID, reversalRequest()));

        assertEquals("FINANCE_PERIOD_NOT_OPEN", exception.getCode());
        verify(dbFinanceJournal, never()).allocateManualReversalJournalNumber(anyInt());
    }

    @Test
    void theReversalReasonIsCarriedIntoTheAuditRecordRatherThanAFixedMessage() {
        FinanceJournalEntryItem original = postedJournal();
        stubExistingJournal(original);
        when(dbFinanceJournal.getJournalLines(COMPANY_ID, JOURNAL_ID)).thenReturn(balancedPersistedLines());
        when(dbFinanceJournal.allocateManualReversalJournalNumber(COMPANY_ID)).thenReturn("RJ-000004");
        when(dbFinanceJournal.createPostedManualReversalJournal(any(), anyString(), any(), any(),
                anyString(), anyInt())).thenReturn(REVERSAL_JOURNAL_ID);
        when(dbFinanceJournal.markOriginalJournalReversed(anyInt(), any(), any(), anyInt())).thenReturn(1);
        when(dbFinanceJournal.getJournalById(COMPANY_ID, REVERSAL_JOURNAL_ID)).thenReturn(reversalJournal());
        when(dbFinanceJournal.getJournalLines(COMPANY_ID, REVERSAL_JOURNAL_ID)).thenReturn(balancedPersistedLines());
        FinanceJournalReversalRequest request = reversalRequest();
        request.setReason("posted to the wrong cost center");

        service.reversePostedManualJournalForAuthenticatedUser(PRINCIPAL, JOURNAL_ID, request);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(financeAuditService).recordEvent(anyString(), anyInt(), any(), anyString(), anyString(),
                anyString(), payload.capture(), eq("posted to the wrong cost center"));
        assertEquals(JOURNAL_ID.toString(), payload.getValue().get("originalJournalEntryId"));
        assertEquals(REVERSAL_JOURNAL_ID.toString(), payload.getValue().get("reversalJournalEntryId"));
        assertEquals("RJ-000004", payload.getValue().get("reversalJournalNumber"));
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private DbFinanceJournal.FiscalPeriodPostingInfo period(String status) {
        return new DbFinanceJournal.FiscalPeriodPostingInfo(
                FISCAL_PERIOD_ID,
                UUID.fromString("00000000-0000-0000-0000-000000000201"),
                PERIOD_START,
                PERIOD_END,
                status);
    }

    private FinanceAccountItem postableAccount(UUID accountId) {
        FinanceAccountItem account = new FinanceAccountItem();
        account.setAccountId(accountId);
        account.setCompanyId(COMPANY_ID);
        account.setAccountCode("1010");
        account.setAccountName("Cash on hand");
        account.setAccountType("asset");
        account.setNormalBalance("debit");
        account.setPostable(true);
        account.setStatus("active");
        account.setCurrencyCode("EGP");
        return account;
    }

    private User actor() {
        return new User(ACTOR_USER_ID, ACTOR, "hash", "amina@example.com",
                "Amina", "Saleh", "01000000000", "Accountant", 2, BRANCH_ID, null);
    }

    private FinanceManualJournalCreateRequest createRequest() {
        FinanceManualJournalCreateRequest request = new FinanceManualJournalCreateRequest();
        request.setCompanyId(COMPANY_ID);
        request.setBranchId(BRANCH_ID);
        request.setPostingDate(POSTING_DATE);
        request.setFiscalPeriodId(FISCAL_PERIOD_ID);
        request.setDescription("Rent accrual for January");
        request.setCurrencyCode("EGP");
        request.setExchangeRate(BigDecimal.ONE);
        request.setLines(lines(
                debitLine(DEBIT_ACCOUNT_ID, "600.0000"),
                creditLine(CREDIT_ACCOUNT_ID, "600.0000")));
        return request;
    }

    private FinanceManualJournalUpdateRequest updateRequest() {
        FinanceManualJournalUpdateRequest request = new FinanceManualJournalUpdateRequest();
        request.setCompanyId(COMPANY_ID);
        request.setBranchId(BRANCH_ID);
        request.setPostingDate(POSTING_DATE);
        request.setFiscalPeriodId(FISCAL_PERIOD_ID);
        request.setDescription("Rent accrual for January, corrected");
        request.setCurrencyCode("EGP");
        request.setExchangeRate(BigDecimal.ONE);
        request.setVersion(4);
        request.setLines(lines(
                debitLine(DEBIT_ACCOUNT_ID, "600.0000"),
                creditLine(CREDIT_ACCOUNT_ID, "600.0000")));
        return request;
    }

    private FinanceJournalReversalRequest reversalRequest() {
        FinanceJournalReversalRequest request = new FinanceJournalReversalRequest();
        request.setCompanyId(COMPANY_ID);
        request.setPostingDate(POSTING_DATE);
        request.setFiscalPeriodId(FISCAL_PERIOD_ID);
        request.setReason("duplicate entry");
        request.setVersion(6);
        return request;
    }

    private ArrayList<FinanceManualJournalLineRequest> lines(FinanceManualJournalLineRequest... items) {
        ArrayList<FinanceManualJournalLineRequest> list = new ArrayList<>();
        for (FinanceManualJournalLineRequest item : items) {
            list.add(item);
        }
        return list;
    }

    private FinanceManualJournalLineRequest debitLine(UUID accountId, String amount) {
        FinanceManualJournalLineRequest line = new FinanceManualJournalLineRequest();
        line.setAccountId(accountId);
        line.setDebitAmount(new BigDecimal(amount));
        line.setCreditAmount(BigDecimal.ZERO);
        return line;
    }

    private FinanceManualJournalLineRequest creditLine(UUID accountId, String amount) {
        FinanceManualJournalLineRequest line = new FinanceManualJournalLineRequest();
        line.setAccountId(accountId);
        line.setDebitAmount(BigDecimal.ZERO);
        line.setCreditAmount(new BigDecimal(amount));
        return line;
    }

    private FinanceJournalEntryItem journal(String status, String sourceModule) {
        FinanceJournalEntryItem journal = new FinanceJournalEntryItem();
        journal.setJournalEntryId(JOURNAL_ID);
        journal.setCompanyId(COMPANY_ID);
        journal.setBranchId(BRANCH_ID);
        journal.setJournalType("adjustment");
        journal.setSourceModule(sourceModule);
        journal.setPostingDate(POSTING_DATE);
        journal.setFiscalPeriodId(FISCAL_PERIOD_ID);
        journal.setDescription("Rent accrual for January");
        journal.setStatus(status);
        journal.setCurrencyCode("EGP");
        journal.setExchangeRate(BigDecimal.ONE);
        journal.setTotalDebit(new BigDecimal("600.0000"));
        journal.setTotalCredit(new BigDecimal("600.0000"));
        journal.setVersion(4);
        return journal;
    }

    private FinanceJournalEntryItem draftJournal() {
        FinanceJournalEntryItem journal = journal("draft", "manual");
        journal.setJournalNumber("DRAFT-" + JOURNAL_ID);
        return journal;
    }

    private FinanceJournalEntryItem validatedJournal() {
        FinanceJournalEntryItem journal = journal("validated", "manual");
        journal.setJournalNumber("DRAFT-" + JOURNAL_ID);
        return journal;
    }

    private FinanceJournalEntryItem postedJournal() {
        FinanceJournalEntryItem journal = journal("posted", "manual");
        journal.setJournalNumber("MJ-000019");
        journal.setPostedAt(Instant.parse("2026-01-16T09:00:00Z"));
        journal.setPostedBy(ACTOR_USER_ID);
        journal.setVersion(6);
        return journal;
    }

    private FinanceJournalEntryItem reversalJournal() {
        FinanceJournalEntryItem journal = journal("posted", "manual");
        journal.setJournalEntryId(REVERSAL_JOURNAL_ID);
        journal.setJournalNumber("RJ-000004");
        journal.setJournalType("reversal");
        journal.setReversalOfJournalId(JOURNAL_ID);
        journal.setPostedAt(Instant.parse("2026-01-20T09:00:00Z"));
        journal.setPostedBy(ACTOR_USER_ID);
        return journal;
    }

    private ArrayList<FinanceJournalLineItem> balancedPersistedLines() {
        return persistedLines("600.0000", "600.0000");
    }

    private ArrayList<FinanceJournalLineItem> persistedLines(String debit, String credit) {
        ArrayList<FinanceJournalLineItem> lines = new ArrayList<>();
        lines.add(persistedLine(DEBIT_ACCOUNT_ID, debit, null));
        lines.add(persistedLine(CREDIT_ACCOUNT_ID, null, credit));
        return lines;
    }

    private FinanceJournalLineItem persistedLine(UUID accountId, String debit, String credit) {
        FinanceJournalLineItem line = new FinanceJournalLineItem();
        line.setJournalLineId(UUID.randomUUID());
        line.setCompanyId(COMPANY_ID);
        line.setJournalEntryId(JOURNAL_ID);
        line.setAccountId(accountId);
        line.setBranchId(BRANCH_ID);
        line.setPostingDate(POSTING_DATE);
        line.setFiscalPeriodId(FISCAL_PERIOD_ID);
        line.setDebitAmount(debit == null ? BigDecimal.ZERO : new BigDecimal(debit));
        line.setCreditAmount(credit == null ? BigDecimal.ZERO : new BigDecimal(credit));
        line.setCurrencyCode("EGP");
        line.setExchangeRate(BigDecimal.ONE);
        return line;
    }

    private void stubExistingJournal(FinanceJournalEntryItem journal) {
        when(dbFinanceJournal.journalExists(COMPANY_ID, JOURNAL_ID)).thenReturn(true);
        when(dbFinanceJournal.getJournalById(COMPANY_ID, JOURNAL_ID)).thenReturn(journal);
    }

    private void stubCreatedDraft() {
        FinanceJournalEntryItem created = draftJournal();
        when(dbFinanceJournal.createManualDraftJournal(any(), anyString(), any(), any()))
                .thenReturn(created);
        when(dbFinanceJournal.getJournalLines(COMPANY_ID, JOURNAL_ID))
                .thenReturn(balancedPersistedLines());
    }
}
