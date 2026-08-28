package com.example.valueinsoftbackend.Service.billing;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BillingInstaPayMetricsTest {

    @Test
    void exposesOnlyLowCardinalityReceiptDecisionAndQueueSignals() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        BillingInstaPayMetrics metrics = new BillingInstaPayMetrics(registry);

        metrics.receiptSubmitted("AMOUNT_MATCHED", false);
        metrics.receiptSubmitted("unexpected-tenant-specific-value", true);
        metrics.reviewQueueObserved("PENDING", 7);
        metrics.decisionApplied("APPROVE", false);

        assertEquals(1.0, registry.get("valueinsoft.billing.instapay.receipts")
                .tag("outcome", "submitted").tag("ocr_status", "amount_matched").counter().count());
        assertEquals(1.0, registry.get("valueinsoft.billing.instapay.receipts")
                .tag("outcome", "replay").tag("ocr_status", "unknown").counter().count());
        assertEquals(7.0, registry.get("valueinsoft.billing.instapay.pending_receipts").gauge().value());
        assertEquals(1.0, registry.get("valueinsoft.billing.instapay.decisions")
                .tag("decision", "approve").tag("outcome", "applied").counter().count());
    }
}
