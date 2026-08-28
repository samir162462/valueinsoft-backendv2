package com.example.valueinsoftbackend.ExceptionPack;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

class HeavyOperationBusyExceptionHandlerTest {

    @Test
    void returnsStable429ContractWithRetryAfter() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/products/export/pdf");

        var response = handler.handleHeavyOperationBusy(new HeavyOperationBusyException(15), request);

        assertThat(response.getStatusCode().value()).isEqualTo(429);
        assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("15");
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo("HEAVY_OPERATION_BUSY");
        assertThat(response.getBody().getMessage())
                .isEqualTo("Another large import or export is running. Try again shortly.");
    }
}
