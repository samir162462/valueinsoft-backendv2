package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosOrder;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosShiftPeriod;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.ShiftOrderAggregate;
import com.example.valueinsoftbackend.Model.Shift.Shift;
import com.example.valueinsoftbackend.Service.client.ClientReceiptService;
import com.example.valueinsoftbackend.Service.finance.FinanceOperationalPostingService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ShiftServiceReadMemoryTest {

    @Test
    void activeShiftUsesExactAggregateAndNeverEmbedsOrders() {
        DbPosShiftPeriod shifts = mock(DbPosShiftPeriod.class);
        DbPosOrder orders = mock(DbPosOrder.class);
        ShiftService service = service(shifts, orders);
        Shift shift = shift("OPEN");
        when(shifts.getActiveShift(7, 11)).thenReturn(shift);
        when(shifts.getCashMovements(7, 9)).thenReturn(List.of());
        when(shifts.computeExpectedCash(7, 9)).thenReturn(BigDecimal.TEN);
        when(orders.summarizeShiftOrders(7, 11, 9)).thenReturn(new ShiftOrderAggregate(
                80, new BigDecimal("1000"), new BigDecimal("850"),
                new BigDecimal("100"), new BigDecimal("50")));

        Shift result = service.getActiveShift(7, 11);

        assertEquals(80, result.getOrderCount());
        assertEquals(new BigDecimal("850"), result.getNetSales());
        assertEquals(null, result.getOrders());
        verify(orders).summarizeShiftOrders(7, 11, 9);
    }

    @Test
    void closedShiftUsesPersistedSnapshotAndNeverQueriesOrders() {
        DbPosShiftPeriod shifts = mock(DbPosShiftPeriod.class);
        DbPosOrder orders = mock(DbPosOrder.class);
        ShiftService service = service(shifts, orders);
        Shift shift = shift("CLOSED");
        shift.setNetSales(new BigDecimal("850"));
        when(shifts.getShiftById(7, 9)).thenReturn(shift);
        when(shifts.getCashMovements(7, 9)).thenReturn(List.of());
        when(shifts.computeExpectedCash(7, 9)).thenReturn(BigDecimal.TEN);

        Shift result = service.getShiftById(7, 9);

        assertEquals(new BigDecimal("850"), result.getNetSales());
        assertEquals(null, result.getOrders());
        verify(orders, never()).summarizeShiftOrders(7, 11, 9);
    }

    private ShiftService service(DbPosShiftPeriod shifts, DbPosOrder orders) {
        return new ShiftService(shifts, orders, mock(ClientReceiptService.class),
                mock(FinanceOperationalPostingService.class));
    }

    private Shift shift(String status) {
        Shift shift = new Shift();
        shift.setShiftId(9);
        shift.setBranchId(11);
        shift.setStatus(status);
        return shift;
    }
}
