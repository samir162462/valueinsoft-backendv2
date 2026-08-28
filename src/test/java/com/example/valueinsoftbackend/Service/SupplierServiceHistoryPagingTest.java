package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.DatabaseRequests.DbSupplier;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.InventoryTransaction;
import com.example.valueinsoftbackend.Model.Response.SupplierReturnsPageResponse;
import com.example.valueinsoftbackend.Model.Response.SupplierSalesPageResponse;
import com.example.valueinsoftbackend.Model.SupplierBProduct;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SupplierServiceHistoryPagingTest {

    @Test
    void salesPagesHaveNoGapsOrDuplicates() {
        DbSupplier repository = mock(DbSupplier.class);
        SupplierService service = new SupplierService(repository);
        List<InventoryTransaction> firstRows = sales(100, 49);
        List<InventoryTransaction> secondRows = sales(50, 0);
        when(repository.findSupplierSalesPage(11, 22, 7, null, null, 51))
                .thenReturn(firstRows);
        Timestamp cursorTime = firstRows.get(49).getTime();
        when(repository.findSupplierSalesPage(11, 22, 7, cursorTime, 51, 51))
                .thenReturn(secondRows);

        SupplierSalesPageResponse first =
                service.getSupplierSalesPage(7, 11, 22, null, null, null);
        SupplierSalesPageResponse second = service.getSupplierSalesPage(
                7, 11, 22, first.nextBeforeTime(), first.nextBeforeId(), null);

        List<Integer> ids = new ArrayList<>();
        first.items().forEach(row -> ids.add(row.getTransId()));
        second.items().forEach(row -> ids.add(row.getTransId()));
        Set<Integer> unique = new HashSet<>(ids);
        assertEquals(100, ids.size());
        assertEquals(100, unique.size());
        assertEquals(100, ids.get(0));
        assertEquals(1, ids.get(99));
        assertTrue(first.hasMore());
        assertFalse(second.hasMore());
    }

    @Test
    void returnsPageClampsSizeAndRequestsOneLookaheadRow() {
        DbSupplier repository = mock(DbSupplier.class);
        SupplierService service = new SupplierService(repository);
        when(repository.findSupplierReturnsPage(11, 22, 7, null, null, 201))
                .thenReturn(List.of());

        SupplierReturnsPageResponse page =
                service.getSupplierReturnsPage(7, 11, 22, null, null, 9_999);

        assertEquals(200, page.pageSize());
        verify(repository).findSupplierReturnsPage(11, 22, 7, null, null, 201);
    }

    @Test
    void partialCursorIsRejectedBeforeQuerying() {
        DbSupplier repository = mock(DbSupplier.class);
        SupplierService service = new SupplierService(repository);

        assertThrows(ApiException.class, () -> service.getSupplierSalesPage(
                7, 11, 22, Instant.parse("2026-08-19T08:00:00Z"), null, 50));

        verifyNoInteractions(repository);
    }

    @Test
    void legacyHistoryMethodsDelegateToTheBoundedTwoHundredRowPages() {
        DbSupplier repository = mock(DbSupplier.class);
        SupplierService service = new SupplierService(repository);
        when(repository.findSupplierSalesPage(11, 22, 7, null, null, 201))
                .thenReturn(List.of());
        when(repository.findSupplierReturnsPage(11, 22, 7, null, null, 201))
                .thenReturn(List.of());

        assertEquals(List.of(), service.getSupplierSales(7, 11, 22));
        assertEquals(List.of(), service.getSupplierBoughtProducts(7, 11, 22));

        verify(repository).findSupplierSalesPage(11, 22, 7, null, null, 201);
        verify(repository).findSupplierReturnsPage(11, 22, 7, null, null, 201);
    }

    private List<InventoryTransaction> sales(int fromInclusive, int toExclusive) {
        List<InventoryTransaction> rows = new ArrayList<>();
        for (int id = fromInclusive; id > toExclusive; id--) {
            rows.add(new InventoryTransaction(
                    id, id, "Product", null, "user", 22, "Add", 1, 10,
                    "cash", Timestamp.from(Instant.parse("2026-08-19T08:00:00Z").minusSeconds(100 - id)),
                    0, id));
        }
        return rows;
    }
}
