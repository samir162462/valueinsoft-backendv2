package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosOrder;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosShiftPeriod;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Order;
import com.example.valueinsoftbackend.Model.OrderDetails;
import com.example.valueinsoftbackend.Model.Shift.Shift;
import com.example.valueinsoftbackend.Service.finance.FinanceOperationalPostingService;
import com.example.valueinsoftbackend.loyalty.service.LoyaltyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A POS sale taken offline can be replayed long after the shift it was rung up in has
 * closed. The server binds an order to whichever shift is open at posting time, so without
 * this check the sale lands in the wrong shift — inflating one reconciliation and starving
 * another, and surfacing much later as an unexplained cash variance nobody can trace.
 *
 * These tests pin the two properties that make the check worth having: it rejects before
 * anything is written, and it never lets the client's asserted shift become the binding.
 */
class PosSalePostingServiceShiftValidationTest {

    private static final int COMPANY_ID = 9;
    private static final int BRANCH_ID = 3;

    private DbPosOrder dbPosOrder;
    private DbPosShiftPeriod dbPosShiftPeriod;
    private PosSalePostingService service;

    @BeforeEach
    void setUp() {
        dbPosOrder = mock(DbPosOrder.class);
        dbPosShiftPeriod = mock(DbPosShiftPeriod.class);
        service = new PosSalePostingService(
                dbPosOrder,
                dbPosShiftPeriod,
                mock(FinanceOperationalPostingService.class),
                mock(LoyaltyService.class));
    }

    @Test
    void rejectsWhenTheAssertedShiftIsNotTheOpenOne() {
        when(dbPosShiftPeriod.getActiveShift(COMPANY_ID, BRANCH_ID)).thenReturn(shift(43));

        ApiException error = assertThrows(ApiException.class,
                () -> service.postSale(COMPANY_ID, orderExpectingShift(42)));

        assertEquals("POS_SHIFT_MISMATCH", error.getCode());
        // The whole point is that nothing is written. A rejection that still inserted the
        // order would leave the misfiled sale it was meant to prevent.
        verify(dbPosOrder, never()).addOrder(any(), anyInt());
    }

    @Test
    void rejectsWhenNoShiftIsOpenAtAll() {
        when(dbPosShiftPeriod.getActiveShift(COMPANY_ID, BRANCH_ID)).thenReturn(null);

        ApiException error = assertThrows(ApiException.class,
                () -> service.postSale(COMPANY_ID, orderExpectingShift(42)));

        assertEquals("POS_SHIFT_CLOSED", error.getCode());
        verify(dbPosOrder, never()).addOrder(any(), anyInt());
    }

    @Test
    void proceedsWhenTheAssertedShiftIsTheOpenOne() {
        when(dbPosShiftPeriod.getActiveShift(COMPANY_ID, BRANCH_ID)).thenReturn(shift(42));
        when(dbPosOrder.addOrder(any(), anyInt())).thenReturn(idempotencyHit());

        service.postSale(COMPANY_ID, orderExpectingShift(42));

        verify(dbPosOrder).addOrder(any(), anyInt());
    }

    @Test
    void skipsTheCheckEntirelyForAnOnlineSale() {
        when(dbPosOrder.addOrder(any(), anyInt())).thenReturn(idempotencyHit());

        // expectedShiftId is null for an online sale, which posts inside the shift it was
        // rung up in. Looking up the shift at all would be wasted work on the hot path.
        service.postSale(COMPANY_ID, orderExpectingShift(null));

        verify(dbPosShiftPeriod, never()).getActiveShift(anyInt(), anyInt());
        verify(dbPosOrder).addOrder(any(), anyInt());
    }

    /**
     * Returning an idempotency hit short-circuits everything downstream of `addOrder`, which
     * keeps these tests about shift validation rather than about finance posting, loyalty
     * and receivables. The shift check runs before that branch, so it is still exercised.
     */
    private com.example.valueinsoftbackend.Model.Response.CreateOrderResult idempotencyHit() {
        return new com.example.valueinsoftbackend.Model.Response.CreateOrderResult(
                1, "R-1", true, null, null);
    }

    private Shift shift(int shiftId) {
        Shift shift = new Shift();
        shift.setShiftId(shiftId);
        return shift;
    }

    private Order orderExpectingShift(Integer expectedShiftId) {
        ArrayList<OrderDetails> details = new ArrayList<>();
        details.add(new OrderDetails(0, 1, "Item", 1, 100, 100, 1, 0, List.of(), List.of()));
        Order order = new Order(
                0,
                new Timestamp(System.currentTimeMillis()),
                "Walk-in",
                "Dirict",
                0,
                100,
                "cashier",
                BRANCH_ID,
                0,
                100,
                0,
                details);
        order.setExpectedShiftId(expectedShiftId);
        return order;
    }
}
