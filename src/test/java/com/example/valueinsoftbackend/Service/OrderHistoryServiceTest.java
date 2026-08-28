package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosOrder;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Response.OrderHeaderPageResponse;
import com.example.valueinsoftbackend.Model.Response.OrderHeaderResponse;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderHistoryServiceTest {

    @Test
    void rejectsRangesLongerThanThirtyOneDaysBeforeQuerying() {
        DbPosOrder orders = mock(DbPosOrder.class);
        OrderHistoryService service = new OrderHistoryService(orders);

        ApiException error = assertThrows(ApiException.class, () -> service.byPeriod(
                7,
                11,
                LocalDateTime.of(2026, 1, 1, 0, 0),
                LocalDateTime.of(2026, 2, 2, 0, 0),
                null,
                50));

        assertEquals("POS_ORDER_RANGE_TOO_LARGE", error.getCode());
        verify(orders, never()).findOrderHeadersByPeriod(
                eq(7), eq(11), any(), any(), any(), eq(51));
    }

    @Test
    void capsPageAtTwoHundredAndReturnsStableNextCursor() {
        DbPosOrder orders = mock(DbPosOrder.class);
        OrderHistoryService service = new OrderHistoryService(orders);
        LocalDateTime from = LocalDateTime.of(2026, 1, 1, 0, 0);
        LocalDateTime to = from.plusDays(1);
        List<OrderHeaderResponse> fetched = headers(300, 201);
        when(orders.findOrderHeadersByPeriod(
                7, 11, Timestamp.valueOf(from), Timestamp.valueOf(to), 301, 201))
                .thenReturn(fetched);

        OrderHeaderPageResponse page = service.byPeriod(7, 11, from, to, 301, 500);

        assertEquals(200, page.items().size());
        assertEquals(101, page.nextCursor());
        assertEquals(200, page.pageSize());
        assertTrue(page.hasMore());
    }

    @Test
    void clientHistoryUsesFiftyRowDefaultAndOneLookahead() {
        DbPosOrder orders = mock(DbPosOrder.class);
        OrderHistoryService service = new OrderHistoryService(orders);
        when(orders.findOrderHeadersByClient(7, 11, 19, null, 51))
                .thenReturn(headers(80, 51));

        OrderHeaderPageResponse page = service.byClient(7, 11, 19, null, null);

        assertEquals(50, page.items().size());
        assertEquals(31, page.nextCursor());
        verify(orders).findOrderHeadersByClient(7, 11, 19, null, 51);
    }

    @Test
    void legacyClientHistorySqlHasAnAbsoluteTwoHundredRowCap() throws Exception {
        String source = Files.readString(Path.of("src", "main", "java", "com", "example",
                "valueinsoftbackend", "DatabaseRequests", "DbPOS", "DbPosOrder.java"));
        int method = source.indexOf("getOrdersByClientId(");
        int nextMethod = source.indexOf("public ", method + 10);
        String body = source.substring(method, nextMethod);

        assertTrue(body.contains("LIMIT 200"));
    }

    private List<OrderHeaderResponse> headers(int firstId, int count) {
        ArrayList<OrderHeaderResponse> rows = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            int orderId = firstId - index;
            rows.add(new OrderHeaderResponse(
                    orderId,
                    Timestamp.valueOf("2026-01-01 10:00:00"),
                    "Customer",
                    "CASH",
                    0,
                    100,
                    "cashier",
                    11,
                    19,
                    20,
                    0,
                    5,
                    "receipt-" + orderId));
        }
        return rows;
    }
}
