package com.example.valueinsoftbackend.Service.client;

import com.example.valueinsoftbackend.DatabaseRequests.DbMoney.DBMClientReceipt;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Response.ClientReceiptsPageResponse;
import com.example.valueinsoftbackend.Model.Sales.ClientReceipt;
import com.example.valueinsoftbackend.Service.finance.FinanceOperationalPostingService;
import com.example.valueinsoftbackend.Service.openitems.ArOpenItemService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ClientReceiptPagingServiceTest {

    @Test
    void pageClampsAtTwoHundredAndPreservesExactTotals() {
        DBMClientReceipt repository = mock(DBMClientReceipt.class);
        ClientReceiptService service = service(repository);
        List<ClientReceipt> rows = receipts(201);
        when(repository.findClientReceiptsPage(7, 22, null, null, null, 201)).thenReturn(rows);
        when(repository.getClientReceiptTotals(7, 22, null))
                .thenReturn(new DBMClientReceipt.ClientReceiptTotals(900, BigDecimal.valueOf(12345)));

        ClientReceiptsPageResponse page = service.getClientReceiptsPage(7, 22, null, null, 9_999);

        assertEquals(200, page.items().size());
        assertEquals(200, page.pageSize());
        assertTrue(page.hasMore());
        assertEquals(900, page.totalCount());
        assertEquals(BigDecimal.valueOf(12345), page.totalAmount());
        assertEquals(3, page.nextBeforeId());
    }

    @Test
    void partialCursorAndRangesOverThirtyOneDaysFailBeforeQuery() {
        DBMClientReceipt repository = mock(DBMClientReceipt.class);
        ClientReceiptService service = service(repository);

        assertThrows(ApiException.class, () -> service.getClientReceiptsPage(
                7, 22, Instant.parse("2026-08-19T08:00:00Z"), null, 50));
        assertThrows(ApiException.class, () -> service.getBranchReceiptsPage(
                7, 11, "2026-06-01T00:00:00Z", "2026-08-19T00:00:00Z", null, null, 50));

        verifyNoInteractions(repository);
    }

    private ClientReceiptService service(DBMClientReceipt repository) {
        return new ClientReceiptService(
                repository, mock(FinanceOperationalPostingService.class), mock(ArOpenItemService.class));
    }

    private List<ClientReceipt> receipts(int count) {
        List<ClientReceipt> rows = new ArrayList<>();
        Instant base = Instant.parse("2026-08-19T08:00:00Z");
        for (int id = count + 1; id > 1; id--) {
            rows.add(new ClientReceipt(id, "Payment", BigDecimal.ONE,
                    Timestamp.from(base.minusSeconds(count + 1L - id)), "owner", 22, 11));
        }
        return rows;
    }
}
