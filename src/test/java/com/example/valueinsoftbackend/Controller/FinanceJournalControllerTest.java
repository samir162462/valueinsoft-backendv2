package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Model.Finance.FinanceJournalDetailResponse;
import com.example.valueinsoftbackend.Model.Finance.FinanceJournalEntryItem;
import com.example.valueinsoftbackend.Model.Finance.FinanceJournalLineItem;
import com.example.valueinsoftbackend.Model.Request.Finance.FinanceJournalReversalRequest;
import com.example.valueinsoftbackend.Model.Request.Finance.FinanceManualJournalCreateRequest;
import com.example.valueinsoftbackend.Model.Request.Finance.FinanceManualJournalUpdateRequest;
import com.example.valueinsoftbackend.Service.finance.FinanceJournalService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.security.Principal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * HTTP surface over the manual journal lifecycle.
 *
 * <p>This controller holds no logic — every method forwards to {@code FinanceJournalService},
 * which is where the guards, the capability checks and the optimistic locking live (covered by
 * {@code FinanceJournalServiceTest}). Duplicating those assertions here would imply the controller
 * enforces something it does not, so these tests cover only what a pure delegator can still get
 * wrong, and on this controller that is a real risk rather than a theoretical one.
 *
 * <p>{@code getJournals} forwards <b>eleven</b> parameters, and they are not all distinguishable
 * by type: {@code status}, {@code journalType} and {@code sourceModule} are three consecutive
 * {@code String}s, {@code fromDate} and {@code toDate} two consecutive {@code LocalDate}s, and
 * {@code limit} and {@code offset} two consecutive {@code Integer}s. Any transposition inside
 * those runs compiles, type-checks, and silently filters or pages by the wrong thing. Every test
 * below therefore spells the arguments out literally rather than using matchers, with values
 * chosen so a swap cannot pass.
 *
 * <p>The other thing a delegator can lose is the caller's identity. The service derives the actor
 * and every capability check from {@code principal.getName()}, so an endpoint that dropped or
 * substituted it would authorize the wrong user against a ledger.
 */
class FinanceJournalControllerTest {

    private static final String CALLER = "amina : Accountant";
    private static final int COMPANY_ID = 7;
    private static final int BRANCH_ID = 3;
    private static final UUID JOURNAL_ID = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID FISCAL_PERIOD_ID = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final LocalDate FROM = LocalDate.of(2026, 1, 1);
    private static final LocalDate TO = LocalDate.of(2026, 1, 31);

    private FinanceJournalService financeJournalService;
    private FinanceJournalController controller;

    private final Principal principal = () -> CALLER;

    @BeforeEach
    void setUp() {
        financeJournalService = Mockito.mock(FinanceJournalService.class);
        controller = new FinanceJournalController(financeJournalService);
    }

    // ---------------------------------------------------------------------
    // The eleven-argument listing
    // ---------------------------------------------------------------------

    @Test
    void listingForwardsAllElevenArgumentsInPosition() {
        // Distinct, non-interchangeable values in each same-typed run: a swap of status and
        // journalType, of the two dates, or of limit and offset all fail here.
        controller.getJournals(principal, COMPANY_ID, BRANCH_ID, FISCAL_PERIOD_ID, FROM, TO,
                "posted", "sales", "manual", 50, 100);

        verify(financeJournalService).getJournalsForAuthenticatedUser(
                CALLER, COMPANY_ID, BRANCH_ID, FISCAL_PERIOD_ID, FROM, TO,
                "posted", "sales", "manual", 50, 100);
    }

    @Test
    void anUnfilteredListingForwardsEveryOptionalArgumentAsNull() {
        // Every filter is optional. The controller must pass the absences through rather than
        // substituting defaults, because the service distinguishes "no filter" from a value — it
        // applies its own paging defaults only when limit and offset arrive null.
        controller.getJournals(principal, COMPANY_ID, null, null, null, null,
                null, null, null, null, null);

        verify(financeJournalService).getJournalsForAuthenticatedUser(
                CALLER, COMPANY_ID, null, null, null, null, null, null, null, null, null);
    }

    @Test
    void theDateWindowIsNotReorderedOnTheWayThrough() {
        // fromDate and toDate are adjacent LocalDates, and the service rejects an inverted range
        // with FINANCE_DATE_RANGE_INVALID — so a transposition here would turn a valid request
        // into a 400 that the caller cannot explain.
        controller.getJournals(principal, COMPANY_ID, null, null, FROM, TO,
                null, null, null, null, null);

        verify(financeJournalService).getJournalsForAuthenticatedUser(
                anyString(), anyInt(), any(), any(), eq(FROM), eq(TO),
                any(), any(), any(), any(), any());
    }

    @Test
    void theListingResultIsReturnedUntouched() {
        ArrayList<FinanceJournalEntryItem> journals = new ArrayList<>();
        when(financeJournalService.getJournalsForAuthenticatedUser(
                anyString(), anyInt(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(journals);

        assertSame(journals, controller.getJournals(principal, COMPANY_ID, null, null, null, null,
                null, null, null, null, null));
    }

    // ---------------------------------------------------------------------
    // Lifecycle endpoints
    // ---------------------------------------------------------------------

    @Test
    void creatingADraftForwardsTheCallerAndTheRequestBody() {
        FinanceManualJournalCreateRequest request = new FinanceManualJournalCreateRequest();

        controller.createManualDraftJournal(principal, request);

        verify(financeJournalService).createManualDraftJournalForAuthenticatedUser(CALLER, request);
    }

    @Test
    void updatingADraftPairsThePathIdWithTheBody() {
        // The journal id comes from the path and the company id from the body, so the two travel
        // separately and the service is what checks they belong together.
        FinanceManualJournalUpdateRequest request = new FinanceManualJournalUpdateRequest();

        controller.updateManualDraftJournal(principal, JOURNAL_ID, request);

        verify(financeJournalService).updateManualDraftJournalForAuthenticatedUser(
                CALLER, JOURNAL_ID, request);
    }

    @Test
    void voidingADraftForwardsTheCompanyJournalAndVersionInPosition() {
        // companyId, journalEntryId and version arrive from three different places — query param,
        // path, query param — and the version is the optimistic lock. Getting the order wrong
        // would send a version where a company id belongs.
        controller.voidManualDraftJournal(principal, JOURNAL_ID, COMPANY_ID, 4);

        verify(financeJournalService).voidManualDraftJournalForAuthenticatedUser(
                CALLER, COMPANY_ID, JOURNAL_ID, 4);
    }

    @Test
    void validatingADraftForwardsTheSameThreeInTheSameOrder() {
        controller.validateManualDraftJournal(principal, JOURNAL_ID, COMPANY_ID, 4);

        verify(financeJournalService).validateManualDraftJournalForAuthenticatedUser(
                CALLER, COMPANY_ID, JOURNAL_ID, 4);
    }

    @Test
    void postingForwardsTheVersionTheCallerHeldNotOneTheControllerInvents() {
        // The version is the caller's optimistic-lock token. Substituting or defaulting it here
        // would defeat the FINANCE_VERSION_CONFLICT check and let a stale client post a journal
        // that had changed underneath it.
        controller.postValidatedManualJournal(principal, JOURNAL_ID, COMPANY_ID, 9);

        verify(financeJournalService).postValidatedManualJournalForAuthenticatedUser(
                CALLER, COMPANY_ID, JOURNAL_ID, 9);
    }

    @Test
    void reversingForwardsThePathIdAndTheReversalRequest() {
        // Note the asymmetry with void/validate/post: reversal takes its company id and version
        // from the body rather than query parameters, so this endpoint has a different shape from
        // its three siblings for no reason visible here.
        FinanceJournalReversalRequest request = new FinanceJournalReversalRequest();

        controller.reversePostedManualJournal(principal, JOURNAL_ID, request);

        verify(financeJournalService).reversePostedManualJournalForAuthenticatedUser(
                CALLER, JOURNAL_ID, request);
    }

    // ---------------------------------------------------------------------
    // Detail reads
    // ---------------------------------------------------------------------

    @Test
    void readingADetailPairsTheCompanyWithTheJournal() {
        // Argument order flips relative to the path: the URL reads /{journalEntryId}?companyId=,
        // while the service takes (name, companyId, journalEntryId). Both are identifiers, so a
        // swap would compile and simply find nothing.
        FinanceJournalDetailResponse detail = new FinanceJournalDetailResponse();
        when(financeJournalService.getJournalDetailForAuthenticatedUser(CALLER, COMPANY_ID, JOURNAL_ID))
                .thenReturn(detail);

        assertSame(detail, controller.getJournalDetail(principal, JOURNAL_ID, COMPANY_ID));
    }

    @Test
    void readingLinesPairsTheCompanyWithTheJournalTheSameWay() {
        ArrayList<FinanceJournalLineItem> lines = new ArrayList<>();
        when(financeJournalService.getJournalLinesForAuthenticatedUser(CALLER, COMPANY_ID, JOURNAL_ID))
                .thenReturn(lines);

        assertSame(lines, controller.getJournalLines(principal, JOURNAL_ID, COMPANY_ID));
    }

    // ---------------------------------------------------------------------
    // Identity
    // ---------------------------------------------------------------------

    @Test
    void everyEndpointForwardsTheFullPrincipalIncludingItsRoleSuffix() {
        // The principal arrives as "name : role". The service splits it to resolve the actor but
        // authorizes on the whole string, so the controller must not trim or normalise it — see
        // FinanceJournalServiceTest.postingResolvesTheActorFromTheBaseUserName.
        controller.getJournals(principal, COMPANY_ID, null, null, null, null, null, null, null, null, null);
        controller.createManualDraftJournal(principal, new FinanceManualJournalCreateRequest());
        controller.updateManualDraftJournal(principal, JOURNAL_ID, new FinanceManualJournalUpdateRequest());
        controller.voidManualDraftJournal(principal, JOURNAL_ID, COMPANY_ID, 1);
        controller.validateManualDraftJournal(principal, JOURNAL_ID, COMPANY_ID, 1);
        controller.postValidatedManualJournal(principal, JOURNAL_ID, COMPANY_ID, 1);
        controller.reversePostedManualJournal(principal, JOURNAL_ID, new FinanceJournalReversalRequest());
        controller.getJournalDetail(principal, JOURNAL_ID, COMPANY_ID);
        controller.getJournalLines(principal, JOURNAL_ID, COMPANY_ID);

        verify(financeJournalService).getJournalsForAuthenticatedUser(eq(CALLER), anyInt(),
                any(), any(), any(), any(), any(), any(), any(), any(), any());
        verify(financeJournalService).createManualDraftJournalForAuthenticatedUser(eq(CALLER), any());
        verify(financeJournalService).updateManualDraftJournalForAuthenticatedUser(eq(CALLER), any(), any());
        verify(financeJournalService).voidManualDraftJournalForAuthenticatedUser(eq(CALLER), anyInt(), any(), anyInt());
        verify(financeJournalService).validateManualDraftJournalForAuthenticatedUser(eq(CALLER), anyInt(), any(), anyInt());
        verify(financeJournalService).postValidatedManualJournalForAuthenticatedUser(eq(CALLER), anyInt(), any(), anyInt());
        verify(financeJournalService).reversePostedManualJournalForAuthenticatedUser(eq(CALLER), any(), any());
        verify(financeJournalService).getJournalDetailForAuthenticatedUser(eq(CALLER), anyInt(), any());
        verify(financeJournalService).getJournalLinesForAuthenticatedUser(eq(CALLER), anyInt(), any());
    }
}
