package com.example.valueinsoftbackend.Service.openitems;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/** Phase 8 operational metrics for the AR/AP open-items write and reconciliation paths. */
@Component
public class OpenItemsMetrics {

    private final MeterRegistry registry;

    public OpenItemsMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public Timer.Sample startAllocation() {
        return Timer.start(registry);
    }

    public void finishAllocation(Timer.Sample sample, String side, String source, String outcome) {
        sample.stop(Timer.builder("valueinsoft.openitems.allocation.latency")
                .description("AR/AP allocation latency")
                .tag("side", side)
                .tag("source", source)
                .tag("outcome", outcome)
                .publishPercentileHistogram()
                .register(registry));
    }

    public void recordIdempotencyReplay(String side, String source) {
        Counter.builder("valueinsoft.openitems.idempotency.replays")
                .description("Allocation requests served by idempotent replay")
                .tag("side", side)
                .tag("source", source)
                .register(registry)
                .increment();
    }

    public void recordTriggerRejection(String side, String source) {
        Counter.builder("valueinsoft.openitems.trigger.rejections")
                .description("Database integrity rejections from an open-items allocation path")
                .tag("side", side)
                .tag("source", source)
                .register(registry)
                .increment();
    }

    public void updateReconciliationDrift(int companyId, String side, BigDecimal variance) {
        DistributionSummary.builder("valueinsoft.openitems.reconciliation.drift")
                .description("Observed absolute AR/AP subledger-to-control variance")
                .tag("side", side)
                .register(registry)
                .record(variance == null ? 0D : variance.abs().doubleValue());
    }
}
