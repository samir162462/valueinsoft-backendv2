package com.example.valueinsoftbackend.Controller.MoneyController;

import com.example.valueinsoftbackend.Model.Response.SupplierReceiptsPageResponse;
import com.example.valueinsoftbackend.Service.SupplierReceiptService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SupplierReceiptControllerPagingTest {

    @Test
    void pageAuthorizesCompanyAndDelegatesCompositeCursor() {
        SupplierReceiptService service = mock(SupplierReceiptService.class);
        AuthorizationService authorization = mock(AuthorizationService.class);
        SupplierReceiptController controller = new SupplierReceiptController(service, authorization);
        Instant before = Instant.parse("2026-08-19T08:00:00Z");
        SupplierReceiptsPageResponse expected = new SupplierReceiptsPageResponse(
                List.of(), null, null, false, 50, 0, BigDecimal.ZERO);
        when(service.getSupplierReceiptsPage(7, 22, 3, before, 500, 50)).thenReturn(expected);

        SupplierReceiptsPageResponse actual = controller.supplierReceiptsPage(
                7, 22, 3, before, 500, 50, () -> "owner");

        assertSame(expected, actual);
        verify(authorization).assertAuthenticatedCapability(
                "owner", 7, 3, "finance.entry.read");
    }

    @Test
    @SuppressWarnings("removal")
    void legacyRouteAdvertisesTheBoundedSuccessor() {
        SupplierReceiptService service = mock(SupplierReceiptService.class);
        AuthorizationService authorization = mock(AuthorizationService.class);
        SupplierReceiptController controller = new SupplierReceiptController(service, authorization);
        when(service.getSupplierReceipts(7, 22, null)).thenReturn(List.of());

        ResponseEntity<Object> response = controller.supplierReceipts(7, 22, null, () -> "owner");

        assertEquals("true", response.getHeaders().getFirst("Deprecation"));
        assertEquals("</SR/v2/7/22?size=200>; rel=\"successor-version\"",
                response.getHeaders().getFirst("Link"));
    }
}
