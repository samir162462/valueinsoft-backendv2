package com.example.valueinsoftbackend.Service.payroll;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The payroll run status graph.
 *
 * <p>This class has no collaborators and two methods, so the tests are cheap — but the thing being
 * tested is a lookup table, and a lookup table is exactly the kind of code that gets edited by
 * hand and reviewed by eye. The whole graph is therefore pinned twice: once edge by edge, saying
 * what each status may become, and once exhaustively, asserting that all 88 pairs outside the
 * table are refused. The second assertion is what makes an accidentally widened entry fail rather
 * than pass quietly.
 *
 * <p>One consequence of the table is worth stating because nothing else in the codebase states it:
 * {@code REVERSED} is reachable only from {@code POSTED}, so a run stops being reversible the
 * moment the first payment lands. See {@link #aRunStopsBeingReversibleOnceAnyPaymentHasLanded}.
 */
class PayrollStateMachineServiceTest {

    /** Every status the table knows about, including the three terminal ones. */
    private static final List<String> ALL_STATUSES = List.of(
            "DRAFT",
            "CALCULATED",
            "APPROVED",
            "POSTING_IN_PROGRESS",
            "FAILED_POSTING",
            "POSTED",
            "PARTIALLY_PAID",
            "PAID",
            "CANCELLED",
            "REVERSED");

    /** The twelve legal edges, spelled out independently of the implementation's own map. */
    private static final Set<String> LEGAL_EDGES = Set.of(
            "DRAFT>CALCULATED",
            "DRAFT>CANCELLED",
            "CALCULATED>APPROVED",
            "CALCULATED>CANCELLED",
            "APPROVED>POSTING_IN_PROGRESS",
            "POSTING_IN_PROGRESS>POSTED",
            "POSTING_IN_PROGRESS>FAILED_POSTING",
            "FAILED_POSTING>POSTING_IN_PROGRESS",
            "POSTED>PARTIALLY_PAID",
            "POSTED>PAID",
            "POSTED>REVERSED",
            "PARTIALLY_PAID>PAID");

    private PayrollStateMachineService service;

    @BeforeEach
    void setUp() {
        service = new PayrollStateMachineService();
    }

    // ---------------------------------------------------------------------
    // assertTransition: the graph, edge by edge
    // ---------------------------------------------------------------------

    @Test
    void aDraftRunMayBeCalculatedOrCancelled() {
        assertDoesNotThrow(() -> service.assertTransition("DRAFT", "CALCULATED"));
        assertDoesNotThrow(() -> service.assertTransition("DRAFT", "CANCELLED"));
    }

    @Test
    void aCalculatedRunMayBeApprovedOrCancelled() {
        assertDoesNotThrow(() -> service.assertTransition("CALCULATED", "APPROVED"));
        assertDoesNotThrow(() -> service.assertTransition("CALCULATED", "CANCELLED"));
    }

    @Test
    void anApprovedRunMayOnlyBeginPosting() {
        assertDoesNotThrow(() -> service.assertTransition("APPROVED", "POSTING_IN_PROGRESS"));

        // Notably not straight to POSTED: the in-progress state is what makes a crash mid-posting
        // recoverable rather than indistinguishable from a completed run.
        assertThrows(ApiException.class, () -> service.assertTransition("APPROVED", "POSTED"));
    }

    @Test
    void anApprovedRunCanNoLongerBeCancelled() {
        // Cancellation is available from DRAFT and CALCULATED only. Once approved, the way out is
        // POSTED then REVERSED, which leaves a reversal record instead of erasing the run.
        assertThrows(ApiException.class, () -> service.assertTransition("APPROVED", "CANCELLED"));
    }

    @Test
    void postingEitherCompletesOrFails() {
        assertDoesNotThrow(() -> service.assertTransition("POSTING_IN_PROGRESS", "POSTED"));
        assertDoesNotThrow(() -> service.assertTransition("POSTING_IN_PROGRESS", "FAILED_POSTING"));
    }

    @Test
    void aFailedPostingMayBeRetriedAndOnlyRetried() {
        assertDoesNotThrow(() -> service.assertTransition("FAILED_POSTING", "POSTING_IN_PROGRESS"));

        // No escape hatch to CANCELLED or back to APPROVED: a run that has attempted posting must
        // reach POSTED before it can be reversed, so a half-posted run cannot be quietly dropped.
        assertThrows(ApiException.class, () -> service.assertTransition("FAILED_POSTING", "CANCELLED"));
        assertThrows(ApiException.class, () -> service.assertTransition("FAILED_POSTING", "APPROVED"));
    }

    @Test
    void aPostedRunMayBePaidPartiallyPaidOrReversed() {
        assertDoesNotThrow(() -> service.assertTransition("POSTED", "PARTIALLY_PAID"));
        assertDoesNotThrow(() -> service.assertTransition("POSTED", "PAID"));
        assertDoesNotThrow(() -> service.assertTransition("POSTED", "REVERSED"));
    }

    @Test
    void aPartiallyPaidRunMayOnlyBeCompleted() {
        assertDoesNotThrow(() -> service.assertTransition("PARTIALLY_PAID", "PAID"));
        assertThrows(ApiException.class, () -> service.assertTransition("PARTIALLY_PAID", "POSTED"));
    }

    @Test
    void aRunStopsBeingReversibleOnceAnyPaymentHasLanded() {
        // Recorded, not endorsed. REVERSED is reachable from POSTED alone, so a run found to be
        // wrong after the first payslip is paid has no reversal path through this state machine —
        // not from PARTIALLY_PAID and not from PAID. That may well be the intent, since reversing
        // a partly-disbursed payroll is a genuinely messy operation, but it is currently an
        // unstated consequence of a table rather than a documented rule.
        assertThrows(ApiException.class, () -> service.assertTransition("PARTIALLY_PAID", "REVERSED"));
        assertThrows(ApiException.class, () -> service.assertTransition("PAID", "REVERSED"));
    }

    @Test
    void paidCancelledAndReversedAreTerminal() {
        for (String terminal : List.of("PAID", "CANCELLED", "REVERSED")) {
            for (String target : ALL_STATUSES) {
                ApiException exception = assertThrows(ApiException.class,
                        () -> service.assertTransition(terminal, target),
                        terminal + " should not transition to " + target);
                assertEquals("PAYROLL_INVALID_STATUS_TRANSITION", exception.getCode());
            }
        }
    }

    @Test
    void aRunCannotTransitionToItself() {
        for (String status : ALL_STATUSES) {
            assertThrows(ApiException.class, () -> service.assertTransition(status, status),
                    status + " should not transition to itself");
        }
    }

    // ---------------------------------------------------------------------
    // assertTransition: everything outside the table
    // ---------------------------------------------------------------------

    @Test
    void everyPairOutsideTheTableIsRefusedAndEveryPairInsideItIsAllowed() {
        Set<String> observedLegal = new HashSet<>();

        for (String current : ALL_STATUSES) {
            for (String target : ALL_STATUSES) {
                String edge = current + ">" + target;
                boolean expectedLegal = LEGAL_EDGES.contains(edge);
                try {
                    service.assertTransition(current, target);
                    observedLegal.add(edge);
                    assertTrue(expectedLegal, "unexpected legal transition: " + edge);
                } catch (ApiException exception) {
                    assertTrue(!expectedLegal, "expected " + edge + " to be legal but it was refused");
                    assertEquals("PAYROLL_INVALID_STATUS_TRANSITION", exception.getCode());
                }
            }
        }

        // Both directions: nothing extra is permitted, and nothing declared is missing.
        assertEquals(LEGAL_EDGES, observedLegal);
    }

    @Test
    void anInvalidTransitionIsAConflictCarryingItsOwnCode() {
        ApiException exception = assertThrows(ApiException.class, () ->
                service.assertTransition("PAID", "DRAFT"));

        assertEquals("PAYROLL_INVALID_STATUS_TRANSITION", exception.getCode());
        assertEquals(HttpStatus.CONFLICT, exception.getStatus());
    }

    @Test
    void anUnknownStatusFailsClosedRatherThanFallingThrough() {
        // getOrDefault(current, Set.of()) is what makes this safe. Replacing it with a get() and
        // a null check would be an easy "cleanup" that turns an unknown status into an NPE, and
        // replacing it with a permissive default would open every transition at once.
        assertThrows(ApiException.class, () -> service.assertTransition("ARCHIVED", "PAID"));
        assertThrows(ApiException.class, () -> service.assertTransition("DRAFT", "ARCHIVED"));
        assertThrows(ApiException.class, () -> service.assertTransition("", "DRAFT"));
    }

    @Test
    void statusMatchingIsCaseSensitive() {
        // The table is keyed on upper case. Anything reaching this service from a database column
        // or a request body must already be normalised — nothing here will do it.
        assertThrows(ApiException.class, () -> service.assertTransition("draft", "CALCULATED"));
        assertThrows(ApiException.class, () -> service.assertTransition("DRAFT", "calculated"));
        assertThrows(ApiException.class, () -> service.assertTransition("Draft", "Calculated"));
    }

    @Test
    void aNullStatusOnEitherSideIsRefusedRatherThanThrowingNullPointer() {
        assertEquals("PAYROLL_INVALID_STATUS_TRANSITION",
                assertThrows(ApiException.class, () -> service.assertTransition(null, "CALCULATED")).getCode());
        assertEquals("PAYROLL_INVALID_STATUS_TRANSITION",
                assertThrows(ApiException.class, () -> service.assertTransition("DRAFT", null)).getCode());
        assertEquals("PAYROLL_INVALID_STATUS_TRANSITION",
                assertThrows(ApiException.class, () -> service.assertTransition(null, null)).getCode());
    }

    // ---------------------------------------------------------------------
    // validateRunEditable
    // ---------------------------------------------------------------------

    @Test
    void onlyDraftAndCalculatedRunsAreEditable() {
        assertDoesNotThrow(() -> service.validateRunEditable("DRAFT"));
        assertDoesNotThrow(() -> service.validateRunEditable("CALCULATED"));
    }

    @Test
    void everyStatusFromApprovedOnwardsIsFrozen() {
        // The boundary is the point of approval: once a run is approved, its figures are what
        // somebody signed off on, so editing has to go through a new run rather than in place.
        for (String frozen : List.of("APPROVED", "POSTING_IN_PROGRESS", "FAILED_POSTING",
                "POSTED", "PARTIALLY_PAID", "PAID", "CANCELLED", "REVERSED")) {
            ApiException exception = assertThrows(ApiException.class,
                    () -> service.validateRunEditable(frozen),
                    frozen + " must not be editable");
            assertEquals("PAYROLL_RUN_NOT_EDITABLE", exception.getCode());
            assertEquals(HttpStatus.CONFLICT, exception.getStatus());
        }
    }

    @Test
    void anUnknownOrNullStatusIsNotEditable() {
        assertEquals("PAYROLL_RUN_NOT_EDITABLE",
                assertThrows(ApiException.class, () -> service.validateRunEditable("ARCHIVED")).getCode());
        assertEquals("PAYROLL_RUN_NOT_EDITABLE",
                assertThrows(ApiException.class, () -> service.validateRunEditable(null)).getCode());
        assertEquals("PAYROLL_RUN_NOT_EDITABLE",
                assertThrows(ApiException.class, () -> service.validateRunEditable("draft")).getCode());
    }

    @Test
    void theEditableSetIsExactlyTheTwoPreApprovalStatuses() {
        // Guards against the editable set drifting to include a posted or paid run, which would
        // let payslip figures change after they had been posted to the ledger.
        for (String status : ALL_STATUSES) {
            boolean expectedEditable = "DRAFT".equals(status) || "CALCULATED".equals(status);
            try {
                service.validateRunEditable(status);
                assertTrue(expectedEditable, status + " should not have been editable");
            } catch (ApiException exception) {
                assertTrue(!expectedEditable, status + " should have been editable");
            }
        }
    }
}
