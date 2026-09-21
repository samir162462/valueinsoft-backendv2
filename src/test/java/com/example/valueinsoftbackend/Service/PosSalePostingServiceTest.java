package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosOrder;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosShiftPeriod;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.OpenItems.OpenItemsWriteModels.CreditCheckResult;
import com.example.valueinsoftbackend.Model.Order;
import com.example.valueinsoftbackend.Model.OrderDetails;
import com.example.valueinsoftbackend.Model.Response.CreateOrderResult;
import com.example.valueinsoftbackend.Model.Shift.Shift;
import com.example.valueinsoftbackend.Service.client.ClientReceiptService;
import com.example.valueinsoftbackend.Service.finance.FinanceOperationalPostingService;
import com.example.valueinsoftbackend.Service.openitems.ArOpenItemService;
import com.example.valueinsoftbackend.Service.openitems.CreditControlService;
import com.example.valueinsoftbackend.Service.openitems.SupplierReceivableService;
import com.example.valueinsoftbackend.loyalty.dto.LoyaltyRecordedEarn;
import com.example.valueinsoftbackend.loyalty.service.LoyaltyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The money rules on the POS posting path.
 *
 * Every rejection here exists to stop a sale being recorded in a state nobody can reconcile
 * later: a partial payment with nothing owing it to, a credit sale with no debtor, a
 * receivable that leaves nothing to collect. They are cheap to break and expensive to
 * discover, because a wrongly-accepted sale does not fail — it just makes the books wrong.
 *
 * Shift validation is covered separately in `PosSalePostingServiceShiftValidationTest`.
 */
class PosSalePostingServiceTest {

    private static final int COMPANY_ID = 9;
    private static final int BRANCH_ID = 3;
    private static final int CLIENT_ID = 55;

    private DbPosOrder dbPosOrder;
    private DbPosShiftPeriod dbPosShiftPeriod;
    private ArOpenItemService arOpenItemService;
    private ClientReceiptService clientReceiptService;
    private SupplierReceivableService supplierReceivableService;
    private CreditControlService creditControlService;
    private LoyaltyService loyaltyService;
    private PosSalePostingService service;

    @BeforeEach
    void setUp() {
        dbPosOrder = mock(DbPosOrder.class);
        dbPosShiftPeriod = mock(DbPosShiftPeriod.class);
        arOpenItemService = mock(ArOpenItemService.class);
        clientReceiptService = mock(ClientReceiptService.class);
        supplierReceivableService = mock(SupplierReceivableService.class);
        creditControlService = mock(CreditControlService.class);
        loyaltyService = mock(LoyaltyService.class);

        service = new PosSalePostingService(dbPosOrder, dbPosShiftPeriod,
                mock(FinanceOperationalPostingService.class), loyaltyService);
        service.setArOpenItemService(arOpenItemService);
        service.setClientReceiptService(clientReceiptService);
        service.setSupplierReceivableService(supplierReceivableService);
        service.setCreditControlService(creditControlService);

        when(dbPosOrder.addOrder(any(), anyInt())).thenReturn(inserted());
        when(creditControlService.checkCreditSale(anyInt(), anyInt(), anyInt(), any()))
                .thenReturn(allowed());
        // The posting path dereferences this result without a null check. That is safe in
        // production — every LoyaltyService return path constructs a record — but an unstubbed
        // mock returns null, which would fail these tests on loyalty rather than on the money
        // rule each of them is actually about. "Nothing earned" is the neutral answer.
        when(loyaltyService.recordOrderEarn(anyInt(), any(), any()))
                .thenReturn(new LoyaltyRecordedEarn(0L, CLIENT_ID, 0, false));
    }

    // ── Idempotency ───────────────────────────────────────────────────────────────────

    @Test
    void aReplayedSaleSkipsEveryDownstreamPosting() {
        when(dbPosOrder.addOrder(any(), anyInt())).thenReturn(replayed());

        service.postSale(COMPANY_ID, cashOrder(100));

        // The first posting already created the open items, cash movement and finance entry.
        // Repeating them would double-count the sale even though the order row did not
        // duplicate.
        verify(dbPosShiftPeriod, never()).insertCashMovement(
                anyInt(), anyInt(), anyInt(), anyString(), any(), anyString(), anyString(),
                any(), any(), anyString(), anyString());
        verify(arOpenItemService, never()).createPosOrderOpenItem(
                anyInt(), anyInt(), anyInt(), anyLong(), any(), any(), anyString(), anyString());
    }

    // ── Partial payment ───────────────────────────────────────────────────────────────

    @Test
    void rejectsAPartialPaymentOnANonCreditSale() {
        Order order = cashOrder(100);
        order.setPaidNowAmount(new BigDecimal("40"));

        ApiException error = assertThrows(ApiException.class, () -> service.postSale(COMPANY_ID, order));

        // Cash sales settle in full. A part-paid cash sale leaves a balance with no
        // receivable behind it, so nothing would ever chase the rest.
        assertEquals("POS_PARTIAL_PAYMENT_REQUIRES_CREDIT", error.getCode());
    }

    @Test
    void allowsACashSalePaidExactlyInFull() {
        Order order = cashOrder(100);
        order.setPaidNowAmount(new BigDecimal("100"));

        service.postSale(COMPANY_ID, order);

        verify(dbPosOrder).addOrder(any(), eq(COMPANY_ID));
    }

    @Test
    void rejectsAPaidNowAmountAboveTheOrderTotal() {
        Order order = cashOrder(100);
        order.setPaidNowAmount(new BigDecimal("150"));

        ApiException error = assertThrows(ApiException.class, () -> service.postSale(COMPANY_ID, order));

        assertEquals("POS_PAID_NOW_AMOUNT_INVALID", error.getCode());
    }

    @Test
    void rejectsANegativePaidNowAmount() {
        Order order = cashOrder(100);
        order.setPaidNowAmount(new BigDecimal("-1"));

        ApiException error = assertThrows(ApiException.class, () -> service.postSale(COMPANY_ID, order));

        assertEquals("POS_PAID_NOW_AMOUNT_INVALID", error.getCode());
    }

    // ── Credit sale requirements ──────────────────────────────────────────────────────

    @Test
    void aClientCreditSaleNeedsAClient() {
        Order order = creditOrder(100);
        order.setClientId(0);

        ApiException error = assertThrows(ApiException.class, () -> service.postSale(COMPANY_ID, order));

        // Without a debtor there is nobody to bill.
        assertEquals("CREDIT_SALE_CLIENT_REQUIRED", error.getCode());
    }

    @Test
    void aSupplierCreditSaleNeedsASupplier() {
        Order order = creditOrder(100);
        order.setReceivablePartyType("SUPPLIER");
        order.setReceivableSupplierId(0);

        ApiException error = assertThrows(ApiException.class, () -> service.postSale(COMPANY_ID, order));

        assertEquals("CREDIT_SALE_SUPPLIER_REQUIRED", error.getCode());
    }

    @Test
    void aCreditSaleMustLeaveSomethingToCollect() {
        Order order = creditOrder(100);
        order.setPaidNowAmount(new BigDecimal("100"));

        ApiException error = assertThrows(ApiException.class, () -> service.postSale(COMPANY_ID, order));

        // Fully paid at the till is a cash sale. Recording it as receivable would open an
        // item with a zero balance that never closes.
        assertEquals("POS_RECEIVABLE_BALANCE_REQUIRED", error.getCode());
    }

    // ── Credit control ────────────────────────────────────────────────────────────────

    @Test
    void surfacesTheCreditControlReasonCodeOnDenial() {
        when(creditControlService.checkCreditSale(anyInt(), anyInt(), anyInt(), any()))
                .thenReturn(denied("CLIENT_CREDIT_BLOCKED", "Client credit status is BLOCKED"));

        ApiException error = assertThrows(ApiException.class,
                () -> service.postSale(COMPANY_ID, creditOrder(100)));

        // The caller needs to know *why* it was refused, not just that it was.
        assertEquals("CLIENT_CREDIT_BLOCKED", error.getCode());
        assertEquals("Client credit status is BLOCKED", error.getMessage());
    }

    @Test
    void checksCreditAgainstTheRemainingBalanceNotTheOrderTotal() {
        Order order = creditOrder(100);
        order.setPaidNowAmount(new BigDecimal("30"));

        service.postSale(COMPANY_ID, order);

        // Only the unpaid part is new exposure. Checking the full total would refuse sales
        // that fit within the limit once the deposit is counted.
        verify(creditControlService).checkCreditSale(
                COMPANY_ID, BRANCH_ID, CLIENT_ID, new BigDecimal("70"));
    }

    @Test
    void doesNotConsultCreditControlForASupplierBuyer() {
        Order order = creditOrder(100);
        order.setReceivablePartyType("SUPPLIER");
        order.setReceivableSupplierId(77);

        service.postSale(COMPANY_ID, order);

        // The client credit limit has no bearing on a supplier's balance.
        verify(creditControlService, never()).checkCreditSale(anyInt(), anyInt(), anyInt(), any());
        verify(supplierReceivableService).recordPosSupplierSale(
                eq(COMPANY_ID), eq(BRANCH_ID), eq(77), eq(501L), any(), any(), any(), any(), anyString());
    }

    // ── Receivable posting ────────────────────────────────────────────────────────────

    @Test
    void opensAnItemForTheFullTotalAndRecordsTheDepositSeparately() {
        Order order = creditOrder(100);
        order.setPaidNowAmount(new BigDecimal("30"));
        when(arOpenItemService.createPosOrderOpenItem(
                anyInt(), anyInt(), anyInt(), anyLong(), any(), any(), anyString(), anyString()))
                .thenReturn(9001L);

        service.postSale(COMPANY_ID, order);

        // The open item carries the whole invoice; the deposit is a receipt against it. Net
        // them here and the payment history disappears.
        verify(arOpenItemService).createPosOrderOpenItem(
                eq(COMPANY_ID), eq(BRANCH_ID), eq(CLIENT_ID), eq(501L),
                eq(new BigDecimal("100")), any(), anyString(), anyString());
        verify(clientReceiptService).recordPosCheckoutPayment(
                eq(COMPANY_ID), eq(BRANCH_ID), eq(CLIENT_ID), eq(9001L),
                eq(new BigDecimal("30")), anyString(), anyString());
    }

    @Test
    void recordsNoReceiptWhenNothingWasPaidUpFront() {
        service.postSale(COMPANY_ID, creditOrder(100));

        verify(arOpenItemService).createPosOrderOpenItem(
                anyInt(), anyInt(), anyInt(), anyLong(), any(), any(), anyString(), anyString());
        verify(clientReceiptService, never()).recordPosCheckoutPayment(
                anyInt(), anyInt(), anyInt(), anyLong(), any(), anyString(), anyString());
    }

    // ── Cash drawer ───────────────────────────────────────────────────────────────────

    @Test
    void recordsTheFullTotalInTheDrawerForACashSale() {
        service.postSale(COMPANY_ID, cashOrder(100));

        verify(dbPosShiftPeriod).insertCashMovement(
                eq(COMPANY_ID), eq(42), eq(BRANCH_ID), eq("CASH_SALE"), eq(new BigDecimal("100")),
                anyString(), anyString(), any(), any(), eq("ORDER"), anyString());
    }

    @Test
    void recordsOnlyTheDepositInTheDrawerForACreditSale() {
        Order order = creditOrder(100);
        order.setPaidNowAmount(new BigDecimal("30"));

        service.postSale(COMPANY_ID, order);

        verify(dbPosShiftPeriod).insertCashMovement(
                eq(COMPANY_ID), eq(42), eq(BRANCH_ID), eq("CASH_SALE"), eq(new BigDecimal("30")),
                anyString(), anyString(), any(), any(), eq("ORDER"), anyString());
    }

    @Test
    void putsNothingInTheDrawerForACardSale() {
        Order order = order(100, "Card");

        service.postSale(COMPANY_ID, order);

        // Card takings never enter the till, so counting them would guarantee a variance at
        // close.
        verify(dbPosShiftPeriod, never()).insertCashMovement(
                anyInt(), anyInt(), anyInt(), anyString(), any(), anyString(), anyString(),
                any(), any(), anyString(), anyString());
    }

    @Test
    void fallsBackToTheOpenShiftWhenTheInsertDidNotReturnOne() {
        when(dbPosOrder.addOrder(any(), anyInt())).thenReturn(insertedWithoutShift());
        Shift open = new Shift();
        open.setShiftId(77);
        when(dbPosShiftPeriod.getActiveShift(COMPANY_ID, BRANCH_ID)).thenReturn(open);

        service.postSale(COMPANY_ID, cashOrder(100));

        verify(dbPosShiftPeriod).insertCashMovement(
                eq(COMPANY_ID), eq(77), eq(BRANCH_ID), eq("CASH_SALE"), any(),
                anyString(), anyString(), any(), any(), eq("ORDER"), anyString());
    }

    @Test
    void skipsTheDrawerEntirelyWhenNoShiftIsOpen() {
        when(dbPosOrder.addOrder(any(), anyInt())).thenReturn(insertedWithoutShift());
        when(dbPosShiftPeriod.getActiveShift(anyInt(), anyInt())).thenReturn(null);

        service.postSale(COMPANY_ID, cashOrder(100));

        verify(dbPosShiftPeriod, never()).insertCashMovement(
                anyInt(), anyInt(), anyInt(), anyString(), any(), anyString(), anyString(),
                any(), any(), anyString(), anyString());
    }

    // ── Fixtures ──────────────────────────────────────────────────────────────────────

    private CreateOrderResult inserted() {
        return new CreateOrderResult(501, "R-501", false, 42,
                Timestamp.valueOf("2026-08-28 10:00:00"));
    }

    private CreateOrderResult insertedWithoutShift() {
        return new CreateOrderResult(501, "R-501", false, null,
                Timestamp.valueOf("2026-08-28 10:00:00"));
    }

    private CreateOrderResult replayed() {
        return new CreateOrderResult(501, "R-501", true, 42,
                Timestamp.valueOf("2026-08-28 10:00:00"));
    }

    private CreditCheckResult allowed() {
        return new CreditCheckResult(true, false, "ENFORCED", BigDecimal.ZERO,
                new BigDecimal("1000"), new BigDecimal("100"), null, null);
    }

    private CreditCheckResult denied(String reasonCode, String message) {
        return new CreditCheckResult(false, false, "ENFORCED", BigDecimal.ZERO,
                new BigDecimal("1000"), new BigDecimal("100"), reasonCode, message);
    }

    /** "Dirict" classifies as CASH; "credit" as RECEIVABLE. See PaymentTypeClassifier. */
    private Order cashOrder(int total) {
        return order(total, "Dirict");
    }

    private Order creditOrder(int total) {
        Order order = order(total, "credit");
        order.setReceivablePartyType("CLIENT");
        order.setPaidNowAmount(BigDecimal.ZERO);
        return order;
    }

    private Order order(int total, String orderType) {
        ArrayList<OrderDetails> details = new ArrayList<>();
        details.add(new OrderDetails(0, 1, "Item", 1, total, total, 1, 0, List.of(), List.of()));
        Order order = new Order(
                0, new Timestamp(System.currentTimeMillis()), "Walk-in", orderType,
                0, total, "cashier.one", BRANCH_ID, CLIENT_ID, total, 0, details);
        order.setIdempotencyKey("idem-key-1");
        return order;
    }
}
