package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosOrder;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosShiftPeriod;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.ShiftOrderAggregate;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Request.CloseShiftRequest;
import com.example.valueinsoftbackend.Model.Shift.Shift;
import com.example.valueinsoftbackend.Service.client.ClientReceiptService;
import com.example.valueinsoftbackend.Service.finance.FinanceOperationalPostingService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Timestamp;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ShiftServiceCloseCharacterizationTest {

    @Test
    void closePersistsTheCurrentLegacyOrderAggregationExactlyWithoutMaterializingOrders() {
        DbPosShiftPeriod shifts = mock(DbPosShiftPeriod.class);
        DbPosOrder orders = mock(DbPosOrder.class);
        ShiftService service = service(shifts, orders);
        Shift open = shift("OPEN");
        when(shifts.getShiftForUpdate(7, 9)).thenReturn(open);
        when(shifts.computeExpectedCash(7, 9)).thenReturn(BigDecimal.valueOf(90));
        when(orders.summarizeShiftOrders(7, 11, 9)).thenReturn(new ShiftOrderAggregate(
                2, BigDecimal.valueOf(330), BigDecimal.valueOf(295),
                BigDecimal.valueOf(30), BigDecimal.valueOf(5)));
        when(shifts.closeShift(eq(7), eq(9), any(Timestamp.class), eq("cashier"), eq("CLOSED"),
                eq(BigDecimal.valueOf(90)), eq(BigDecimal.valueOf(100.0)), eq(BigDecimal.valueOf(10.0)),
                eq("variance"), eq("note"), eq(2), eq(BigDecimal.valueOf(330)),
                eq(BigDecimal.valueOf(295)), eq(BigDecimal.valueOf(30)), eq(BigDecimal.valueOf(5))))
                .thenReturn(1);

        service.closeShiftWithReconciliation(
                7, 9, new CloseShiftRequest(100, "variance", "note"), "cashier");

        verify(orders).summarizeShiftOrders(7, 11, 9);
        verify(shifts).closeShift(eq(7), eq(9), any(Timestamp.class), eq("cashier"), eq("CLOSED"),
                eq(BigDecimal.valueOf(90)), eq(BigDecimal.valueOf(100.0)), eq(BigDecimal.valueOf(10.0)),
                eq("variance"), eq("note"), eq(2), eq(BigDecimal.valueOf(330)),
                eq(BigDecimal.valueOf(295)), eq(BigDecimal.valueOf(30)), eq(BigDecimal.valueOf(5)));
    }

    @Test
    void failedCloseKeepsTheExistingErrorContractAndStopsBeforeResponseEnrichment() {
        DbPosShiftPeriod shifts = mock(DbPosShiftPeriod.class);
        DbPosOrder orders = mock(DbPosOrder.class);
        ShiftService service = service(shifts, orders);
        when(shifts.getShiftForUpdate(7, 9)).thenReturn(shift("OPEN"));
        when(shifts.computeExpectedCash(7, 9)).thenReturn(BigDecimal.ZERO);
        when(orders.summarizeShiftOrders(7, 11, 9)).thenReturn(new ShiftOrderAggregate(
                0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO));

        ApiException error = assertThrows(ApiException.class, () -> service.closeShiftWithReconciliation(
                7, 9, new CloseShiftRequest(0, null, null), "cashier"));

        assertEquals("SHIFT_CLOSE_FAILED", error.getCode());
        verify(shifts, never()).getShiftById(anyInt(), anyInt());
    }

    @Test
    void nonClosableStatusRejectsBeforeAnyOrderAggregation() {
        DbPosShiftPeriod shifts = mock(DbPosShiftPeriod.class);
        DbPosOrder orders = mock(DbPosOrder.class);
        ShiftService service = service(shifts, orders);
        when(shifts.getShiftForUpdate(7, 9)).thenReturn(shift("CLOSED"));

        ApiException error = assertThrows(ApiException.class, () -> service.closeShiftWithReconciliation(
                7, 9, new CloseShiftRequest(0, null, null), "cashier"));

        assertEquals("SHIFT_NOT_CLOSABLE", error.getCode());
        verify(orders, never()).summarizeShiftOrders(anyInt(), anyInt(), anyInt());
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
