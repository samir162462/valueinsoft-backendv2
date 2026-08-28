package com.example.valueinsoftbackend.Service.inventory;

import com.example.valueinsoftbackend.Model.Inventory.InventoryReconciliationSnapshot;
import com.example.valueinsoftbackend.Model.Request.Inventory.InventoryClientTelemetryRequest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

class InventoryObservabilityMetricsTest {

    @Test
    void recordsBoundedClientEventDurationAndItemCount() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        InventoryObservabilityMetrics metrics = new InventoryObservabilityMetrics(registry);

        metrics.recordClientEvent(new InventoryClientTelemetryRequest(
                10,
                20,
                InventoryClientTelemetryRequest.Event.SEARCH_COMPLETED,
                InventoryClientTelemetryRequest.Outcome.SUCCESS,
                275L,
                12L
        ));

        assertEquals(1.0, registry.get("valueinsoft.inventory.client.events")
                .tags("event", "search_completed", "outcome", "success")
                .counter()
                .count());
        assertEquals(1L, registry.get("valueinsoft.inventory.client.task.duration")
                .tags("event", "search_completed", "outcome", "success")
                .timer()
                .count());
        assertEquals(275.0, registry.get("valueinsoft.inventory.client.task.duration")
                .tags("event", "search_completed", "outcome", "success")
                .timer()
                .totalTime(TimeUnit.MILLISECONDS));
        assertEquals(12.0, registry.get("valueinsoft.inventory.client.task.items")
                .tags("event", "search_completed", "outcome", "success")
                .summary()
                .totalAmount());
    }

    @Test
    void recordsReconciliationStatusWithoutTenantTags() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        InventoryObservabilityMetrics metrics = new InventoryObservabilityMetrics(registry);
        InventoryReconciliationSnapshot snapshot = new InventoryReconciliationSnapshot(
                10,
                20,
                Instant.now(),
                "DRIFT",
                List.of(),
                new InventoryReconciliationSnapshot.Summary(12, 2, 3, 1, 4),
                List.of(),
                true
        );

        metrics.recordReconciliation(snapshot);

        assertEquals(1.0, registry.get("valueinsoft.inventory.reconciliation.runs")
                .tag("status", "drift")
                .counter()
                .count());
        assertEquals(4.0, registry.get("valueinsoft.inventory.reconciliation.discrepancy_rows")
                .tag("status", "drift")
                .summary()
                .totalAmount());
    }
}
