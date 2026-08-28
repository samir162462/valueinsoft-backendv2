package com.example.valueinsoftbackend.Controller.MoneyController;

import com.example.valueinsoftbackend.Model.Response.ClientReceiptsPageResponse;
import com.example.valueinsoftbackend.Service.client.ClientReceiptService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ClientReceiptControllerPagingTest {

    @Test
    void clientAndBranchPagesUseTheirRequiredAuthorizationScopes() {
        ClientReceiptService service = mock(ClientReceiptService.class);
        AuthorizationService authorization = mock(AuthorizationService.class);
        ClientReceiptController controller = new ClientReceiptController(service, authorization);
        ClientReceiptsPageResponse expected = new ClientReceiptsPageResponse(
                List.of(), null, null, false, 50, 0, BigDecimal.ZERO);
        Instant before = Instant.parse("2026-08-19T08:00:00Z");
        when(service.getClientReceiptsPage(7, 22, null, before, 500, 50)).thenReturn(expected);
        when(service.getBranchReceiptsPage(7, 11, "start", "end", null, null, 50)).thenReturn(expected);

        assertSame(expected, controller.clientReceiptsPage(7, 22, null, before, 500, 50, () -> "owner"));
        assertSame(expected, controller.branchReceiptsPage(7, 11, "start", "end", null, null, 50, () -> "owner"));

        verify(authorization).assertAuthenticatedCapability("owner", 7, null, "finance.entry.read");
        verify(authorization).assertAuthenticatedCapability("owner", 7, 11, "finance.entry.read");
    }

    @Test
    void legacyClientReadIsCappedByServiceAndAdvertisesSuccessor() {
        ClientReceiptService service = mock(ClientReceiptService.class);
        AuthorizationService authorization = mock(AuthorizationService.class);
        ClientReceiptController controller = new ClientReceiptController(service, authorization);
        ArrayList<com.example.valueinsoftbackend.Model.Sales.ClientReceipt> rows = new ArrayList<>();
        when(service.getClientReceipts(7, 22)).thenReturn(rows);

        var response = controller.clientReceipts(7, 22, () -> "owner");

        assertSame(rows, response.getBody());
        assertEquals("true", response.getHeaders().getFirst("Deprecation"));
        assertEquals("Wed, 30 Sep 2026 23:59:59 GMT", response.getHeaders().getFirst("Sunset"));
        assertEquals("</CR/v2/7/clients/22?size=200>; rel=\"successor-version\"",
                response.getHeaders().getFirst("Link"));
    }
}
