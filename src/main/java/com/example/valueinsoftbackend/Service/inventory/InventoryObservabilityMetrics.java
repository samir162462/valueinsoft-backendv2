package com.example.valueinsoftbackend.Service.inventory;

import com.example.valueinsoftbackend.Model.Inventory.InventoryReconciliationSnapshot;
import com.example.valueinsoftbackend.Model.Request.Inventory.InventoryClientTelemetryRequest;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * Bounded-cardinality inventory metrics used to establish the Inventory V2
 * baseline and verify migration health. Tenant, branch, product, actor, search
 * text, serial, and request identifiers must never be used as metric tags.
 */
@Component
public class InventoryObservabilityMetrics {

    private final MeterRegistry registry;

    public InventoryObservabilityMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public Timer.Sample startApiRequest() {
        return Timer.start(registry);
    }

    public void finishApiRequest(Timer.Sample sample,
                                 String controller,
                                 String operation,
                                 String outcome) {
        Counter.builder("valueinsoft.inventory.api.requests")
                .description("Inventory API requests grouped by bounded operation and outcome")
                .tag("controller", controller)
                .tag("operation", operation)
                .tag("outcome", outcome)
                .register(registry)
                .increment();

        sample.stop(Timer.builder("valueinsoft.inventory.api.latency")
                .description("Inventory API request latency")
                .tag("controller", controller)
                .tag("operation", operation)
                .tag("outcome", outcome)
                .publishPercentiles(0.50, 0.95, 0.99)
                .publishPercentileHistogram()
                .register(registry));
    }

    public void recordClientEvent(InventoryClientTelemetryRequest request) {
        String event = request.event().name().toLowerCase();
        String outcome = request.outcome().name().toLowerCase();

        Counter.builder("valueinsoft.inventory.client.events")
                .description("Inventory workspace and task events reported by the web client")
                .tag("event", event)
                .tag("outcome", outcome)
                .register(registry)
                .increment();

        if (request.durationMs() != null) {
            Timer.builder("valueinsoft.inventory.client.task.duration")
                    .description("User-observed inventory task duration")
                    .tag("event", event)
                    .tag("outcome", outcome)
                    .publishPercentiles(0.50, 0.95, 0.99)
                    .publishPercentileHistogram()
                    .register(registry)
                    .record(request.durationMs(), TimeUnit.MILLISECONDS);
        }

        if (request.itemCount() != null) {
            DistributionSummary.builder("valueinsoft.inventory.client.task.items")
                    .description("Number of items affected or reported by an inventory task")
                    .tag("event", event)
                    .tag("outcome", outcome)
                    .publishPercentileHistogram()
                    .register(registry)
                    .record(request.itemCount());
        }
    }

    public void recordReconciliation(InventoryReconciliationSnapshot snapshot) {
        String status = String.valueOf(snapshot.status()).toLowerCase();

        Counter.builder("valueinsoft.inventory.reconciliation.runs")
                .description("Inventory reconciliation executions by result")
                .tag("status", status)
                .register(registry)
                .increment();

        long discrepancyRows = snapshot.summary() == null
                ? snapshot.missingObjects().size()
                : snapshot.summary().discrepancyRows();

        DistributionSummary.builder("valueinsoft.inventory.reconciliation.discrepancy_rows")
                .description("Discrepancy rows found by inventory reconciliation")
                .tag("status", status)
                .publishPercentileHistogram()
                .register(registry)
                .record(discrepancyRows);
    }
}
