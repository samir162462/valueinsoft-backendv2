package com.example.valueinsoftbackend.Service.billing;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/** Low-cardinality operational metrics for the manual InstaPay money flow. */
@Component
public class BillingInstaPayMetrics {

    private static final Set<String> OCR_STATUSES = Set.of(
            "AMOUNT_MATCHED", "AMOUNT_MISMATCH", "AMOUNT_UNREADABLE"
    );
    private final MeterRegistry registry;
    private final AtomicLong pendingReceipts = new AtomicLong();

    public BillingInstaPayMetrics(MeterRegistry registry) {
        this.registry = registry;
        Gauge.builder("valueinsoft.billing.instapay.pending_receipts", pendingReceipts, AtomicLong::get)
                .description("Latest observed number of InstaPay receipts pending platform review")
                .register(registry);
    }

    public void receiptSubmitted(String ocrStatus, boolean replay) {
        Counter.builder("valueinsoft.billing.instapay.receipts")
                .description("Submitted or idempotently replayed InstaPay receipt requests")
                .tag("outcome", replay ? "replay" : "submitted")
                .tag("ocr_status", safeOcrStatus(ocrStatus))
                .register(registry)
                .increment();
    }

    public void reviewQueueObserved(String statusFilter, long totalItems) {
        if (statusFilter == null || !"PENDING".equalsIgnoreCase(statusFilter)) {
            return;
        }
        pendingReceipts.set(Math.max(0, totalItems));
    }

    public void decisionApplied(String decision, boolean replay) {
        Counter.builder("valueinsoft.billing.instapay.decisions")
                .description("Applied or idempotently replayed InstaPay reconciliation decisions")
                .tag("decision", safeDecision(decision))
                .tag("outcome", replay ? "replay" : "applied")
                .register(registry)
                .increment();
    }

    private String safeOcrStatus(String value) {
        String normalized = normalize(value);
        return OCR_STATUSES.contains(normalized) ? normalized.toLowerCase(Locale.ROOT) : "unknown";
    }

    private String safeDecision(String value) {
        String normalized = normalize(value);
        return Set.of("APPROVE", "REJECT").contains(normalized)
                ? normalized.toLowerCase(Locale.ROOT)
                : "unknown";
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }
}
