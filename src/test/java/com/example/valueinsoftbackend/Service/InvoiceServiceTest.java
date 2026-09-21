package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.DatabaseRequests.DbBillingWriteModels;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Creating the invoice behind a branch subscription.
 *
 * <p>Small class, but every path through it either bills a customer or records that they have
 * already paid, so the tests are weighted to three things.
 *
 * <p><b>Idempotency by source.</b> A second invoice for the same subscription is a customer billed
 * twice, and the only thing preventing it is the source lookup at the top of {@code ensureInvoice}.
 *
 * <p><b>Argument positions.</b> {@code createInvoice} takes {@code subtotalAmount},
 * {@code totalAmount} and {@code dueAmount} as three adjacent {@code BigDecimal} parameters, and
 * the service passes the same value into the first two. A transposition compiles, type-checks, and
 * produces an invoice whose header disagrees with what the customer owes — so the amounts are
 * asserted positionally with values chosen to be distinguishable.
 *
 * <p><b>The status is derived, not supplied.</b> {@code paid} versus {@code open} falls out of the
 * due amount, and the due amount is floored at zero.
 */
class InvoiceServiceTest {

    private static final long BILLING_ACCOUNT_ID = 55L;
    private static final long BRANCH_SUBSCRIPTION_ID = 4400L;
    private static final long INVOICE_ID = 90210L;
    private static final String CURRENCY = "EGP";
    private static final String LINE_DESCRIPTION = "Branch subscription — September 2026";
    private static final String SUBSCRIPTION_METADATA = "{\"source\":\"modern_branch_subscription\"}";

    private DbBillingWriteModels dbBillingWriteModels;
    private InvoiceService service;

    @BeforeEach
    void setUp() {
        dbBillingWriteModels = Mockito.mock(DbBillingWriteModels.class);
        service = new InvoiceService(dbBillingWriteModels);

        when(dbBillingWriteModels.createInvoice(anyLong(), anyString(), anyString(), anyString(),
                any(), any(), any(), any(), anyString(), anyString(), anyString()))
                .thenReturn(INVOICE_ID);
    }

    // ---------------------------------------------------------------------
    // Idempotency
    // ---------------------------------------------------------------------

    @Test
    void anExistingInvoiceForTheSubscriptionIsReturnedAndNothingIsCreated() {
        // The single most important behaviour here: a repeat call must not bill the customer
        // again. Subscription renewal and provider-webhook settlement can both reach this path
        // for the same subscription.
        when(dbBillingWriteModels.findInvoiceIdBySource("branch_subscription", "4400"))
                .thenReturn(INVOICE_ID);

        long invoiceId = ensureInvoice(new BigDecimal("500.00"), BigDecimal.ZERO);

        assertEquals(INVOICE_ID, invoiceId);
        verify(dbBillingWriteModels, never()).createInvoice(anyLong(), anyString(), anyString(),
                anyString(), any(), any(), any(), any(), anyString(), anyString(), anyString());
        verify(dbBillingWriteModels, never()).createInvoiceLine(anyLong(), any(), anyString(),
                anyInt(), any(), any(), anyString());
    }

    @Test
    void theExistingInvoiceLookupIsKeyedOnTheSubscriptionAsASource() {
        // The source pair is what makes the operation idempotent, and the id is stringified —
        // pinned because a change to either half silently disables the duplicate check.
        when(dbBillingWriteModels.findInvoiceIdBySource(anyString(), anyString())).thenReturn(null);

        ensureInvoice(new BigDecimal("500.00"), BigDecimal.ZERO);

        verify(dbBillingWriteModels).findInvoiceIdBySource("branch_subscription", "4400");
    }

    @Test
    void aNewInvoiceIsCreatedWhenNoneExistsForThatSubscription() {
        when(dbBillingWriteModels.findInvoiceIdBySource(anyString(), anyString())).thenReturn(null);

        long invoiceId = ensureInvoice(new BigDecimal("500.00"), BigDecimal.ZERO);

        assertEquals(INVOICE_ID, invoiceId);
        verify(dbBillingWriteModels).createInvoice(eq(BILLING_ACCOUNT_ID), anyString(), anyString(),
                eq(CURRENCY), any(), any(), any(), any(), anyString(), anyString(), anyString());
    }

    // ---------------------------------------------------------------------
    // Amounts and the derived status
    // ---------------------------------------------------------------------

    @Test
    void subtotalTotalAndDueReachTheInsertInTheRightPositions() {
        // 500 billed, 200 already paid, so 300 outstanding. Three adjacent BigDecimal parameters
        // with three distinguishable values: a swap fails here rather than in production.
        when(dbBillingWriteModels.findInvoiceIdBySource(anyString(), anyString())).thenReturn(null);

        ensureInvoice(new BigDecimal("500.00"), new BigDecimal("200.00"));

        ArgumentCaptor<BigDecimal> subtotal = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<BigDecimal> total = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<BigDecimal> due = ArgumentCaptor.forClass(BigDecimal.class);
        verify(dbBillingWriteModels).createInvoice(anyLong(), anyString(), anyString(), anyString(),
                subtotal.capture(), total.capture(), due.capture(), any(), anyString(), anyString(),
                anyString());

        assertEquals(0, subtotal.getValue().compareTo(new BigDecimal("500.00")));
        assertEquals(0, total.getValue().compareTo(new BigDecimal("500.00")));
        assertEquals(0, due.getValue().compareTo(new BigDecimal("300.00")));
    }

    @Test
    void subtotalAndTotalAreAlwaysTheSameAmount() {
        // Subscription invoices carry no tax or discount line, so the two are deliberately equal.
        // Pinned so that introducing tax has to change this test and think about which is which.
        when(dbBillingWriteModels.findInvoiceIdBySource(anyString(), anyString())).thenReturn(null);

        ensureInvoice(new BigDecimal("500.00"), BigDecimal.ZERO);

        ArgumentCaptor<BigDecimal> subtotal = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<BigDecimal> total = ArgumentCaptor.forClass(BigDecimal.class);
        verify(dbBillingWriteModels).createInvoice(anyLong(), anyString(), anyString(), anyString(),
                subtotal.capture(), total.capture(), any(), any(), anyString(), anyString(), anyString());

        assertEquals(0, subtotal.getValue().compareTo(total.getValue()));
    }

    @Test
    void anInvoiceWithAnOutstandingBalanceIsOpen() {
        when(dbBillingWriteModels.findInvoiceIdBySource(anyString(), anyString())).thenReturn(null);

        ensureInvoice(new BigDecimal("500.00"), new BigDecimal("200.00"));

        verify(dbBillingWriteModels).createInvoice(anyLong(), anyString(), eq("open"), anyString(),
                any(), any(), any(), any(), anyString(), anyString(), anyString());
    }

    @Test
    void anInvoiceSettledInFullAtCreationIsPaidImmediately() {
        // The prepaid case: the customer paid through the provider before the invoice existed, so
        // it is born settled rather than being created open and updated a moment later.
        when(dbBillingWriteModels.findInvoiceIdBySource(anyString(), anyString())).thenReturn(null);

        ensureInvoice(new BigDecimal("500.00"), new BigDecimal("500.00"));

        verify(dbBillingWriteModels).createInvoice(anyLong(), anyString(), eq("paid"), anyString(),
                any(), any(), any(), any(), anyString(), anyString(), anyString());
    }

    @Test
    void anOverpaymentFloorsTheDueAmountAtZeroRatherThanGoingNegative() {
        // A negative due amount would read as credit the customer could draw against, and would
        // sum into any receivables total as a reduction. max(ZERO) is what prevents it.
        when(dbBillingWriteModels.findInvoiceIdBySource(anyString(), anyString())).thenReturn(null);

        ensureInvoice(new BigDecimal("500.00"), new BigDecimal("750.00"));

        ArgumentCaptor<BigDecimal> due = ArgumentCaptor.forClass(BigDecimal.class);
        verify(dbBillingWriteModels).createInvoice(anyLong(), anyString(), eq("paid"), anyString(),
                any(), any(), due.capture(), any(), anyString(), anyString(), anyString());
        assertEquals(0, due.getValue().compareTo(BigDecimal.ZERO));
    }

    @Test
    void anAbsentPaidAmountMeansNothingHasBeenPaid() {
        when(dbBillingWriteModels.findInvoiceIdBySource(anyString(), anyString())).thenReturn(null);

        ensureInvoice(new BigDecimal("500.00"), null);

        ArgumentCaptor<BigDecimal> due = ArgumentCaptor.forClass(BigDecimal.class);
        verify(dbBillingWriteModels).createInvoice(anyLong(), anyString(), eq("open"), anyString(),
                any(), any(), due.capture(), any(), anyString(), anyString(), anyString());
        assertEquals(0, due.getValue().compareTo(new BigDecimal("500.00")));
    }

    @Test
    void theBilledAmountItselfIsRequired() {
        // amountToPay is dereferenced without a null check, so a null is a contract violation
        // rather than a zero invoice. Pinned so that if a guard is added, it is added knowingly.
        when(dbBillingWriteModels.findInvoiceIdBySource(anyString(), anyString())).thenReturn(null);

        assertThrows(NullPointerException.class, () -> ensureInvoice(null, BigDecimal.ZERO));
    }

    // ---------------------------------------------------------------------
    // Identity, source and dates
    // ---------------------------------------------------------------------

    @Test
    void theInvoiceNumberIsDerivedFromTheSubscriptionRatherThanASequence() {
        // SUB-{subscriptionId}. Deterministic rather than sequential, so invoice numbers are not
        // ordered or gap-free — and the source idempotency above is what stops two invoices ever
        // colliding on the same number.
        when(dbBillingWriteModels.findInvoiceIdBySource(anyString(), anyString())).thenReturn(null);

        ensureInvoice(new BigDecimal("500.00"), BigDecimal.ZERO);

        verify(dbBillingWriteModels).createInvoice(anyLong(), eq("SUB-4400"), anyString(), anyString(),
                any(), any(), any(), any(), anyString(), anyString(), anyString());
    }

    @Test
    void theInvoiceRecordsTheSubscriptionAsItsSource() {
        when(dbBillingWriteModels.findInvoiceIdBySource(anyString(), anyString())).thenReturn(null);

        ensureInvoice(new BigDecimal("500.00"), BigDecimal.ZERO);

        verify(dbBillingWriteModels).createInvoice(anyLong(), anyString(), anyString(), anyString(),
                any(), any(), any(), any(), eq("branch_subscription"), eq("4400"), anyString());
    }

    @Test
    void theSubscriptionMetadataIsAConstantRatherThanAConcatenatedString() {
        // Contrast with the JSONB concatenation bug recorded in §0c: this payload interpolates
        // nothing, so there is no value that could make it malformed. Pinned as a constant.
        when(dbBillingWriteModels.findInvoiceIdBySource(anyString(), anyString())).thenReturn(null);

        ensureInvoice(new BigDecimal("500.00"), BigDecimal.ZERO);

        verify(dbBillingWriteModels).createInvoice(anyLong(), anyString(), anyString(), anyString(),
                any(), any(), any(), any(), anyString(), anyString(), eq(SUBSCRIPTION_METADATA));
    }

    @Test
    void anExplicitDueDateIsHonoured() {
        Timestamp dueAt = Timestamp.from(Instant.parse("2026-10-01T00:00:00Z"));
        when(dbBillingWriteModels.findInvoiceIdBySource(anyString(), anyString())).thenReturn(null);

        service.ensureBranchSubscriptionInvoice(BILLING_ACCOUNT_ID, BRANCH_SUBSCRIPTION_ID, CURRENCY,
                new BigDecimal("500.00"), BigDecimal.ZERO, LINE_DESCRIPTION, dueAt);

        verify(dbBillingWriteModels).createInvoice(anyLong(), anyString(), anyString(), anyString(),
                any(), any(), any(), eq(dueAt), anyString(), anyString(), anyString());
    }

    @Test
    void anAbsentDueDateFallsBackToNowRatherThanNull() {
        // due_at is not nullable in the insert, and an invoice with no due date could never age
        // into a dunning run.
        when(dbBillingWriteModels.findInvoiceIdBySource(anyString(), anyString())).thenReturn(null);

        service.ensureBranchSubscriptionInvoice(BILLING_ACCOUNT_ID, BRANCH_SUBSCRIPTION_ID, CURRENCY,
                new BigDecimal("500.00"), BigDecimal.ZERO, LINE_DESCRIPTION, null);

        ArgumentCaptor<Timestamp> dueAt = ArgumentCaptor.forClass(Timestamp.class);
        verify(dbBillingWriteModels).createInvoice(anyLong(), anyString(), anyString(), anyString(),
                any(), any(), any(), dueAt.capture(), anyString(), anyString(), anyString());
        assertNotNull(dueAt.getValue());
    }

    @Test
    void theShorterOverloadSuppliesADueDateOfNow() {
        when(dbBillingWriteModels.findInvoiceIdBySource(anyString(), anyString())).thenReturn(null);
        Instant before = Instant.now().minusSeconds(1);

        service.ensureBranchSubscriptionInvoice(BILLING_ACCOUNT_ID, BRANCH_SUBSCRIPTION_ID, CURRENCY,
                new BigDecimal("500.00"), BigDecimal.ZERO, LINE_DESCRIPTION);

        ArgumentCaptor<Timestamp> dueAt = ArgumentCaptor.forClass(Timestamp.class);
        verify(dbBillingWriteModels).createInvoice(anyLong(), anyString(), anyString(), anyString(),
                any(), any(), any(), dueAt.capture(), anyString(), anyString(), anyString());
        assertTrue(dueAt.getValue().toInstant().isAfter(before),
                "the six-argument overload should date the invoice now");
    }

    // ---------------------------------------------------------------------
    // The invoice line
    // ---------------------------------------------------------------------

    @Test
    void theInvoiceLineCarriesQuantityOneAtTheFullAmount() {
        when(dbBillingWriteModels.findInvoiceIdBySource(anyString(), anyString())).thenReturn(null);
        when(dbBillingWriteModels.invoiceLineExists(INVOICE_ID, BRANCH_SUBSCRIPTION_ID)).thenReturn(false);

        ensureInvoice(new BigDecimal("500.00"), BigDecimal.ZERO);

        ArgumentCaptor<BigDecimal> unitAmount = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<BigDecimal> lineTotal = ArgumentCaptor.forClass(BigDecimal.class);
        verify(dbBillingWriteModels).createInvoiceLine(eq(INVOICE_ID), eq(BRANCH_SUBSCRIPTION_ID),
                eq(LINE_DESCRIPTION), eq(1), unitAmount.capture(), lineTotal.capture(),
                eq(SUBSCRIPTION_METADATA));
        assertEquals(0, unitAmount.getValue().compareTo(new BigDecimal("500.00")));
        assertEquals(0, lineTotal.getValue().compareTo(new BigDecimal("500.00")));
    }

    @Test
    void theLineIsAttachedToTheInvoiceThatWasJustCreated() {
        when(dbBillingWriteModels.findInvoiceIdBySource(anyString(), anyString())).thenReturn(null);

        ensureInvoice(new BigDecimal("500.00"), BigDecimal.ZERO);

        verify(dbBillingWriteModels).invoiceLineExists(INVOICE_ID, BRANCH_SUBSCRIPTION_ID);
        verify(dbBillingWriteModels).createInvoiceLine(eq(INVOICE_ID), eq(BRANCH_SUBSCRIPTION_ID),
                anyString(), anyInt(), any(), any(), anyString());
    }

    @Test
    void theLineExistenceCheckIsVacuousOnAnInvoiceCreatedMomentsEarlier() {
        // Recorded, not endorsed. invoiceLineExists is asked about an invoice id that this method
        // has only just inserted, so it can only ever answer false — the guard is dead on the one
        // path that reaches it. It is harmless, but it reads as protection against a duplicate
        // line that the source idempotency above already prevents. Same shape as the vacuous
        // postable-leaf check recorded in §0e.
        when(dbBillingWriteModels.findInvoiceIdBySource(anyString(), anyString())).thenReturn(null);
        when(dbBillingWriteModels.invoiceLineExists(INVOICE_ID, BRANCH_SUBSCRIPTION_ID)).thenReturn(true);

        ensureInvoice(new BigDecimal("500.00"), BigDecimal.ZERO);

        // Behaviour if it ever did answer true: no line, and an invoice header with no detail.
        verify(dbBillingWriteModels, never()).createInvoiceLine(anyLong(), any(), anyString(),
                anyInt(), any(), any(), anyString());
    }

    // ---------------------------------------------------------------------
    // markPaidByExternalOrderId
    // ---------------------------------------------------------------------

    @Test
    void markingPaidSettlesTheInvoiceAndZeroesWhatIsOwed() {
        service.markPaidByExternalOrderId("paymob", "order-771");

        ArgumentCaptor<BigDecimal> dueAmount = ArgumentCaptor.forClass(BigDecimal.class);
        verify(dbBillingWriteModels).updateInvoiceStatusByExternalOrderId(eq("paymob"), eq("order-771"),
                eq("paid"), dueAmount.capture(), any(Instant.class), anyString());
        assertEquals(0, dueAmount.getValue().compareTo(BigDecimal.ZERO));
    }

    @Test
    void markingPaidStampsThePaymentTimeAndItsOwnMetadata() {
        service.markPaidByExternalOrderId("paymob", "order-771");

        verify(dbBillingWriteModels).updateInvoiceStatusByExternalOrderId(anyString(), anyString(),
                anyString(), any(), any(Instant.class),
                eq("{\"source\":\"provider_payment\",\"status\":\"paid\"}"));
    }

    @Test
    void anExternalOrderIdMatchingNoInvoiceIsIndistinguishableFromSuccess() {
        // Recorded, not endorsed, and the same shape as open question 4 about
        // BranchSubscriptionService — which makes this a pattern rather than an oversight.
        // updateInvoiceStatusByExternalOrderId returns the row count, deliberately; this method
        // discards it and returns void. So a provider callback carrying an order id that matches
        // no payment attempt marks nothing paid, raises nothing, and logs nothing.
        //
        // Leniency is defensible for webhook processing — an unmatched event should not poison the
        // queue — but the customer has paid by the time this runs, so a silent no-op means a
        // settled invoice stays open and ages into dunning. The caller should at minimum log it.
        when(dbBillingWriteModels.updateInvoiceStatusByExternalOrderId(anyString(), anyString(),
                anyString(), any(), any(Instant.class), anyString())).thenReturn(0);

        service.markPaidByExternalOrderId("paymob", "order-that-matches-nothing");

        verify(dbBillingWriteModels).updateInvoiceStatusByExternalOrderId(eq("paymob"),
                eq("order-that-matches-nothing"), eq("paid"), any(), any(Instant.class), anyString());
    }

    @Test
    void theProviderCodeIsForwardedAsGivenForTheQueryToCaseFold() {
        // The repository lowercases both sides of the provider comparison in SQL, so the service
        // deliberately does not normalise here. Pinned so that adding normalisation in one place
        // without the other is a visible change.
        service.markPaidByExternalOrderId("PayMob", "order-771");

        verify(dbBillingWriteModels).updateInvoiceStatusByExternalOrderId(eq("PayMob"), anyString(),
                anyString(), any(), any(Instant.class), anyString());
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private long ensureInvoice(BigDecimal amountToPay, BigDecimal amountPaid) {
        return service.ensureBranchSubscriptionInvoice(
                BILLING_ACCOUNT_ID,
                BRANCH_SUBSCRIPTION_ID,
                CURRENCY,
                amountToPay,
                amountPaid,
                LINE_DESCRIPTION,
                Timestamp.from(Instant.parse("2026-10-01T00:00:00Z")));
    }
}
