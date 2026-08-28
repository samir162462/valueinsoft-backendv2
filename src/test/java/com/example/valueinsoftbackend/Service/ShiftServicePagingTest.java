package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosOrder;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosShiftPeriod;
import com.example.valueinsoftbackend.Model.Response.ShiftPageResponse;
import com.example.valueinsoftbackend.Model.Response.ShiftBranchSummaryResponse;
import com.example.valueinsoftbackend.Model.Shift.Shift;
import com.example.valueinsoftbackend.Service.client.ClientReceiptService;
import com.example.valueinsoftbackend.Service.finance.FinanceOperationalPostingService;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ShiftServicePagingTest {

    @Test
    void keysetPagesHaveNoGapsOrDuplicates() {
        DbPosShiftPeriod repository = mock(DbPosShiftPeriod.class);
        ShiftService service = service(repository);
        when(repository.findBranchShiftsPage(7, 11, null, 51))
                .thenReturn(shifts(100, 50));
        when(repository.findBranchShiftsPage(7, 11, 51, 51))
                .thenReturn(shifts(50, 1));

        ShiftPageResponse first = service.getBranchShiftsPage(7, 11, null, null);
        ShiftPageResponse second = service.getBranchShiftsPage(
                7, 11, first.nextBeforeShiftId(), null);

        assertEquals(50, first.items().size());
        assertTrue(first.hasMore());
        assertEquals(51, first.nextBeforeShiftId());
        assertEquals(50, second.items().size());
        assertFalse(second.hasMore());
        List<Integer> ids = new ArrayList<>();
        first.items().forEach(shift -> ids.add(shift.getShiftId()));
        second.items().forEach(shift -> ids.add(shift.getShiftId()));
        assertEquals(IntStream.rangeClosed(1, 100).map(value -> 101 - value).boxed().toList(), ids);
    }

    @Test
    void requestedPageSizeIsHardCappedAtTwoHundred() {
        DbPosShiftPeriod repository = mock(DbPosShiftPeriod.class);
        ShiftService service = service(repository);
        when(repository.findBranchShiftsPage(7, 11, null, 201))
                .thenReturn(shifts(300, 100));

        ShiftPageResponse page = service.getBranchShiftsPage(7, 11, null, 10_000);

        assertEquals(200, page.pageSize());
        assertEquals(200, page.items().size());
        assertTrue(page.hasMore());
        verify(repository).findBranchShiftsPage(7, 11, null, 201);
    }

    @Test
    void firstPageCarriesExactDatabaseSummaryAndLaterPagesDoNotRecomputeIt() {
        DbPosShiftPeriod repository = mock(DbPosShiftPeriod.class);
        ShiftService service = service(repository);
        ShiftBranchSummaryResponse summary = new ShiftBranchSummaryResponse(
                800, 1, 799, new BigDecimal("12345.67"));
        when(repository.findBranchShiftsPage(7, 11, null, 51)).thenReturn(shifts(50, 1));
        when(repository.summarizeBranchShifts(7, 11)).thenReturn(summary);
        when(repository.findBranchShiftsPage(7, 11, 50, 51)).thenReturn(List.of());

        ShiftPageResponse first = service.getBranchShiftsPage(7, 11, null, 50);
        ShiftPageResponse later = service.getBranchShiftsPage(7, 11, 50, 50);

        assertEquals(summary, first.summary());
        assertEquals(null, later.summary());
        verify(repository).summarizeBranchShifts(7, 11);
    }

    @Test
    void exactShiftLookupReturnsAtMostOneHeaderWithoutSummaryOrOrderLoading() {
        DbPosShiftPeriod repository = mock(DbPosShiftPeriod.class);
        DbPosOrder orders = mock(DbPosOrder.class);
        ShiftService service = new ShiftService(repository, orders,
                mock(ClientReceiptService.class), mock(FinanceOperationalPostingService.class));
        when(repository.findBranchShiftById(7, 11, 900)).thenReturn(shifts(900, 900));

        ShiftPageResponse result = service.getBranchShiftsPage(7, 11, null, 50, 900);

        assertEquals(1, result.items().size());
        assertEquals(900, result.items().getFirst().getShiftId());
        assertFalse(result.hasMore());
        assertEquals(null, result.summary());
        verify(repository).findBranchShiftById(7, 11, 900);
        org.mockito.Mockito.verifyNoInteractions(orders);
    }

    private ShiftService service(DbPosShiftPeriod repository) {
        return new ShiftService(repository, mock(DbPosOrder.class),
                mock(ClientReceiptService.class), mock(FinanceOperationalPostingService.class));
    }

    private List<Shift> shifts(int fromInclusive, int toInclusive) {
        return IntStream.iterate(fromInclusive, value -> value >= toInclusive, value -> value - 1)
                .mapToObj(id -> {
                    Shift shift = new Shift();
                    shift.setShiftId(id);
                    shift.setBranchId(11);
                    return shift;
                })
                .toList();
    }
}
