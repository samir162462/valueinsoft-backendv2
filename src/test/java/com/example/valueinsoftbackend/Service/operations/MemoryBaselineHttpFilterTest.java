package com.example.valueinsoftbackend.Service.operations;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class MemoryBaselineHttpFilterTest {

    @Test
    void recordsActivePeakAndActualResponseBytesWithoutBufferingBody() throws Exception {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MemoryBaselineMetrics metrics = new MemoryBaselineMetrics(registry);
        MemoryBaselineHttpFilter filter = new MemoryBaselineHttpFilter(metrics);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/reports/sales/export");
        MockHttpServletResponse response = new MockHttpServletResponse();
        byte[] payload = "memory-baseline".getBytes(StandardCharsets.UTF_8);

        filter.doFilter(request, response, (req, res) -> {
            assertThat(registry.get("vls.memory.baseline.http.active").gauge().value()).isEqualTo(1);
            res.getOutputStream().write(payload);
        });

        assertThat(registry.get("vls.memory.baseline.http.active").gauge().value()).isZero();
        assertThat(registry.get("vls.memory.baseline.http.max.active").gauge().value()).isEqualTo(1);
        assertThat(registry.get("vls.memory.baseline.operation.active")
                .tag("operation", "export").gauge().value()).isZero();
        assertThat(registry.get("vls.memory.baseline.http.response.bytes")
                .tag("operation", "export").summary().totalAmount()).isEqualTo(payload.length);
        assertThat(response.getContentAsByteArray()).containsExactly(payload);
    }

    @Test
    void classifiesImportExportAndNormalRequestsWithBoundedTags() {
        MockHttpServletRequest importRequest = new MockHttpServletRequest(
                "POST", "/api/inventory/products/import/validate");
        MockHttpServletRequest exportRequest = new MockHttpServletRequest(
                "POST", "/api/reports/sales/export");
        MockHttpServletRequest normalRequest = new MockHttpServletRequest(
                "GET", "/api/inventory/catalog/products/1");

        assertThat(MemoryBaselineHttpFilter.classify(importRequest))
                .isEqualTo(MemoryBaselineMetrics.Operation.IMPORT);
        assertThat(MemoryBaselineHttpFilter.classify(exportRequest))
                .isEqualTo(MemoryBaselineMetrics.Operation.EXPORT);
        assertThat(MemoryBaselineHttpFilter.classify(normalRequest))
                .isEqualTo(MemoryBaselineMetrics.Operation.NORMAL);
    }

    @Test
    void prometheusScrapesAreExcludedFromApplicationConcurrency() throws Exception {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MemoryBaselineMetrics metrics = new MemoryBaselineMetrics(registry);
        MemoryBaselineHttpFilter filter = new MemoryBaselineHttpFilter(metrics);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/prometheus");

        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> { });

        assertThat(registry.get("vls.memory.baseline.http.max.active").gauge().value()).isZero();
    }
}
