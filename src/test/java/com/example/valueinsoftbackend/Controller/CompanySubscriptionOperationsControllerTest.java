package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Service.billing.CompanySubscriptionOperationsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.security.Principal;
import java.time.LocalDate;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * Four read-only views onto a company's subscription spend.
 *
 * Like the other controllers in this package, authorization is enforced by the service
 * (`company.settings.read`, declared on the class-level `@EndpointOwnership` but not applied
 * by it — see the architectural note in BACKEND_TEST_COVERAGE_PLAN.md). So what is left for
 * the controller to get wrong is argument forwarding, and here that is a live risk rather
 * than a theoretical one.
 *
 * `ledger` and `payments` take eleven parameters in an almost identical shape:
 *
 *   ledger  (name, companyId, from, to, currencyCode, direction, transactionType, branchId, search, page, size)
 *   payments(name, companyId, from, to, currencyCode, status,    kind,            branchId, search, page, size)
 *
 * Positions six and seven differ in meaning but not in type — all four are `String`. A
 * copy-paste between the two handlers, or a swap within either pair, compiles and type-checks
 * while filtering by entirely the wrong column. `page` and `size` are adjacent `Integer` for
 * the same reason. Every test below therefore spells the arguments out literally instead of
 * using matchers.
 */
class CompanySubscriptionOperationsControllerTest {

    private static final int COMPANY_ID = 1074;
    private static final LocalDate FROM = LocalDate.of(2026, 1, 1);
    private static final LocalDate TO = LocalDate.of(2026, 3, 31);

    private CompanySubscriptionOperationsService service;
    private CompanySubscriptionOperationsController controller;

    private final Principal principal = () -> "company.owner";

    @BeforeEach
    void setUp() {
        service = mock(CompanySubscriptionOperationsService.class);
        controller = new CompanySubscriptionOperationsController(service);
    }

    @Test
    void summaryForwardsTheCallerCompanyAndDateWindow() {
        controller.summary(principal, COMPANY_ID, FROM, TO, "EGP");

        verify(service).summary("company.owner", COMPANY_ID, FROM, TO, "EGP");
    }

    @Test
    void summaryAllowsAnUnboundedWindow() {
        // Every filter is optional; an unfiltered summary is a legitimate request rather than
        // something the endpoint should reject on the caller's behalf.
        controller.summary(principal, COMPANY_ID, null, null, null);

        verify(service).summary("company.owner", COMPANY_ID, null, null, null);
    }

    @Test
    void ledgerForwardsAllElevenArgumentsInPosition() {
        controller.ledger(principal, COMPANY_ID, FROM, TO, "EGP",
                "credit", "top_up", 7, "invoice", 2, 50);

        // direction="credit", transactionType="top_up" — both String, adjacent, and easy to
        // transpose into a filter that silently matches nothing.
        verify(service).ledger("company.owner", COMPANY_ID, FROM, TO, "EGP",
                "credit", "top_up", 7, "invoice", 2, 50);
    }

    @Test
    void ledgerAllowsEveryOptionalFilterToBeAbsent() {
        controller.ledger(principal, COMPANY_ID, null, null, null,
                null, null, null, null, null, null);

        verify(service).ledger("company.owner", COMPANY_ID, null, null, null,
                null, null, null, null, null, null);
    }

    @Test
    void paymentsForwardsAllElevenArgumentsInPosition() {
        controller.payments(principal, COMPANY_ID, FROM, TO, "EGP",
                "SETTLED", "instapay", 7, "BANK-REF", 3, 25);

        // status="SETTLED", kind="instapay" occupy the same positions that ledger uses for
        // direction and transactionType. Copy-paste between the two handlers is the failure
        // this pins.
        verify(service).payments("company.owner", COMPANY_ID, FROM, TO, "EGP",
                "SETTLED", "instapay", 7, "BANK-REF", 3, 25);
    }

    @Test
    void paymentsAllowsEveryOptionalFilterToBeAbsent() {
        controller.payments(principal, COMPANY_ID, null, null, null,
                null, null, null, null, null, null);

        verify(service).payments("company.owner", COMPANY_ID, null, null, null,
                null, null, null, null, null, null);
    }

    @Test
    void branchesForwardsItsSevenArgumentsInPosition() {
        controller.branches(principal, COMPANY_ID, "EGP", "active", "Main", 1, 20);

        verify(service).branches("company.owner", COMPANY_ID, "EGP", "active", "Main", 1, 20);
    }

    @Test
    void branchesKeepsPageAndSizeTheRightWayRound() {
        // Adjacent Integers with no type distinction: transposed, page 20 of 5 rows returns
        // an empty result that looks like "no data" rather than a bug.
        controller.branches(principal, COMPANY_ID, null, null, null, 5, 100);

        verify(service).branches("company.owner", COMPANY_ID, null, null, null, 5, 100);
    }

    @Test
    void everyEndpointAttributesTheRequestToTheAuthenticatedUser() {
        controller.summary(principal, COMPANY_ID, null, null, null);
        controller.ledger(principal, COMPANY_ID, null, null, null, null, null, null, null, null, null);
        controller.payments(principal, COMPANY_ID, null, null, null, null, null, null, null, null, null);
        controller.branches(principal, COMPANY_ID, null, null, null, null, null);

        // The service scopes results to what this user may see, so dropping the identity
        // would widen every view rather than fail.
        verify(service).summary("company.owner", COMPANY_ID, null, null, null);
        verify(service).ledger("company.owner", COMPANY_ID, null, null, null, null, null, null, null, null, null);
        verify(service).payments("company.owner", COMPANY_ID, null, null, null, null, null, null, null, null, null);
        verify(service).branches("company.owner", COMPANY_ID, null, null, null, null, null);
    }
}
