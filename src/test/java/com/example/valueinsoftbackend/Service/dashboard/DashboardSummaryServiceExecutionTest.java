package com.example.valueinsoftbackend.Service.dashboard;

import com.example.valueinsoftbackend.DatabaseRequests.DbBranch;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Branch;
import com.example.valueinsoftbackend.Model.Request.DashboardSummaryRequest;
import com.example.valueinsoftbackend.Model.Response.DashboardSummaryResponse;
import com.example.valueinsoftbackend.Service.DashboardProviders.DashboardChartProvider;
import com.example.valueinsoftbackend.Service.DashboardProviders.DashboardInventoryProvider;
import com.example.valueinsoftbackend.Service.DashboardProviders.DashboardKpiProvider;
import com.example.valueinsoftbackend.Service.DashboardProviders.DashboardProfitProvider;
import com.example.valueinsoftbackend.Service.DashboardProviders.DashboardTopPerformerProvider;
import com.example.valueinsoftbackend.Service.DashboardSummaryService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DashboardSummaryServiceExecutionTest {

    private DashboardExecutionCoordinator coordinator;

    @AfterEach
    void shutdown() {
        if (coordinator != null) {
            coordinator.shutdown();
        }
    }

    @Test
    void returnsSuccessfulSectionsThroughBoundedCoordinator() {
        Fixture fixture = fixture(2);
        DashboardSummaryResponse.DashboardKpis kpis = new DashboardSummaryResponse.DashboardKpis();
        DashboardSummaryResponse.DashboardComparisons comparisons =
                new DashboardSummaryResponse.DashboardComparisons();
        DashboardSummaryResponse.DashboardCharts charts = new DashboardSummaryResponse.DashboardCharts();
        DashboardSummaryResponse.DashboardTopPerformers performers =
                new DashboardSummaryResponse.DashboardTopPerformers();
        DashboardSummaryResponse.DashboardProfitSummary profit =
                new DashboardSummaryResponse.DashboardProfitSummary();
        DashboardSummaryResponse.DashboardInventoryHealth health =
                new DashboardSummaryResponse.DashboardInventoryHealth();

        when(fixture.kpis.getKpis(1095, 7, "2026-08-22"))
                .thenReturn(new DashboardKpiProvider.KpiPackage(kpis, comparisons));
        when(fixture.charts.getCharts(1095, 7, "2026-08-22")).thenReturn(charts);
        when(fixture.performers.getTopPerformers(1095, 7, "2026-08-22")).thenReturn(performers);
        when(fixture.inventory.getInventoryAlerts(1095, 7)).thenReturn(List.of());
        when(fixture.profit.getProfitSummary(1095, 7, LocalDate.of(2026, 8, 22))).thenReturn(profit);
        when(fixture.inventory.getInventoryHealth(1095, 7)).thenReturn(health);

        DashboardSummaryResponse response = fixture.service.getBranchSummary(1095, request());

        assertSame(kpis, response.getKpis());
        assertSame(charts, response.getCharts());
        assertSame(performers, response.getTopPerformers());
        assertEquals("success", response.getSectionStatus().get("kpis"));
        assertEquals("success", response.getSectionStatus().get("alerts"));
        assertEquals("success", response.getSectionStatus().get("profitSummary"));
        assertFalse(response.getSectionStatus().containsValue("error"));
        assertEquals(0, coordinator.activeRequestCount());
    }

    @Test
    void sectionFailureProducesPartialResponseAndWarning() {
        Fixture fixture = fixture(2);
        when(fixture.kpis.getKpis(1095, 7, "2026-08-22"))
                .thenReturn(new DashboardKpiProvider.KpiPackage(
                        new DashboardSummaryResponse.DashboardKpis(),
                        new DashboardSummaryResponse.DashboardComparisons()));
        when(fixture.charts.getCharts(1095, 7, "2026-08-22"))
                .thenThrow(new IllegalStateException("database timeout"));
        when(fixture.performers.getTopPerformers(1095, 7, "2026-08-22"))
                .thenReturn(new DashboardSummaryResponse.DashboardTopPerformers());
        when(fixture.inventory.getInventoryAlerts(1095, 7)).thenReturn(List.of());
        when(fixture.profit.getProfitSummary(1095, 7, LocalDate.of(2026, 8, 22)))
                .thenReturn(new DashboardSummaryResponse.DashboardProfitSummary());
        when(fixture.inventory.getInventoryHealth(1095, 7))
                .thenReturn(new DashboardSummaryResponse.DashboardInventoryHealth());

        DashboardSummaryResponse response = fixture.service.getBranchSummary(1095, request());

        assertEquals("error", response.getSectionStatus().get("charts"));
        assertEquals("success", response.getSectionStatus().get("kpis"));
        assertEquals("success", response.getSectionStatus().get("topPerformers"));
        assertEquals(1, response.getWarnings().stream()
                .filter(warning -> "charts".equals(warning.getSection()))
                .count());
        assertEquals(0, coordinator.activeRequestCount());
    }

    @Test
    void saturatedDashboardAdmissionReturnsStableBusyContract() {
        Fixture fixture = fixture(1);
        try (var lease = coordinator.acquireRequest()) {
            ApiException busy = assertThrows(ApiException.class,
                    () -> fixture.service.getBranchSummary(1095, request()));
            assertEquals("DASHBOARD_BUSY", busy.getCode());
            assertEquals(503, busy.getStatus().value());
        }
        assertEquals(0, coordinator.activeRequestCount());
    }

    private Fixture fixture(int concurrentRequests) {
        DbBranch branches = mock(DbBranch.class);
        DashboardKpiProvider kpis = mock(DashboardKpiProvider.class);
        DashboardChartProvider charts = mock(DashboardChartProvider.class);
        DashboardTopPerformerProvider performers = mock(DashboardTopPerformerProvider.class);
        DashboardInventoryProvider inventory = mock(DashboardInventoryProvider.class);
        DashboardProfitProvider profit = mock(DashboardProfitProvider.class);
        coordinator = new DashboardExecutionCoordinator(
                2, 8, concurrentRequests, Duration.ZERO, new SimpleMeterRegistry());

        when(branches.getBranchById(7)).thenReturn(new Branch(7, 1095, "Main", "Cairo", null));
        DashboardSummaryService service = new DashboardSummaryService(
                branches, kpis, charts, performers, inventory, profit, coordinator);
        return new Fixture(service, kpis, charts, performers, inventory, profit);
    }

    private DashboardSummaryRequest request() {
        DashboardSummaryRequest request = new DashboardSummaryRequest();
        request.setBranchId(7);
        request.setDate("2026-08-22");
        request.setPeriod("TODAY");
        return request;
    }

    private record Fixture(
            DashboardSummaryService service,
            DashboardKpiProvider kpis,
            DashboardChartProvider charts,
            DashboardTopPerformerProvider performers,
            DashboardInventoryProvider inventory,
            DashboardProfitProvider profit) {
    }
}
