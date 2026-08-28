package com.example.valueinsoftbackend.Service.operations;

import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Low-cardinality metrics used during the Phase 0 memory baseline.
 *
 * <p>Spring Boot already publishes JVM, buffer, thread, GC, process, Hikari and
 * HTTP duration metrics. This component records only the missing application
 * measurements: concurrent requests, peak concurrency, response bytes and
 * request-bound import/export activity.</p>
 */
@Component
@ConditionalOnProperty(prefix = "vls.memory.baseline", name = "enabled", havingValue = "true")
public class MemoryBaselineMetrics {

    public enum Operation {
        NORMAL("normal"),
        IMPORT("import"),
        EXPORT("export");

        private final String tag;

        Operation(String tag) {
            this.tag = tag;
        }

        String tag() {
            return tag;
        }
    }

    private final AtomicInteger activeRequests = new AtomicInteger();
    private final AtomicLong maxActiveRequests = new AtomicLong();
    private final Map<Operation, AtomicInteger> activeOperations = new EnumMap<>(Operation.class);
    private final Map<Operation, AtomicInteger> queueDepths = new EnumMap<>(Operation.class);
    private final Map<Operation, DistributionSummary> responseBytes = new EnumMap<>(Operation.class);

    public MemoryBaselineMetrics(MeterRegistry registry) {
        Gauge.builder("vls.memory.baseline.http.active", activeRequests, AtomicInteger::get)
                .description("Application HTTP requests currently executing")
                .register(registry);
        Gauge.builder("vls.memory.baseline.http.max.active", maxActiveRequests, AtomicLong::get)
                .description("Maximum concurrent application HTTP requests since startup")
                .register(registry);

        for (Operation operation : Operation.values()) {
            AtomicInteger active = new AtomicInteger();
            activeOperations.put(operation, active);
            Gauge.builder("vls.memory.baseline.operation.active", active, AtomicInteger::get)
                    .tag("operation", operation.tag())
                    .description("Request-bound operations currently executing")
                    .register(registry);

            AtomicInteger queueDepth = new AtomicInteger();
            queueDepths.put(operation, queueDepth);
            Gauge.builder("vls.memory.baseline.operation.queue.depth", queueDepth, AtomicInteger::get)
                    .tag("operation", operation.tag())
                    .description("Application-owned queue depth; zero while operations use request threads")
                    .register(registry);

            responseBytes.put(operation, DistributionSummary.builder("vls.memory.baseline.http.response.bytes")
                    .tag("operation", operation.tag())
                    .baseUnit("bytes")
                    .description("HTTP response payload bytes written by operation class")
                    .register(registry));
        }
    }

    public Sample start(Operation operation) {
        int active = activeRequests.incrementAndGet();
        maxActiveRequests.accumulateAndGet(active, Math::max);
        activeOperations.get(operation).incrementAndGet();
        return new Sample(operation);
    }

    public void finish(Sample sample, long bytesWritten) {
        if (!sample.finishOnce()) {
            return;
        }
        activeOperations.get(sample.operation()).decrementAndGet();
        activeRequests.decrementAndGet();
        responseBytes.get(sample.operation()).record(Math.max(0, bytesWritten));
    }

    /** Seam for the bounded admission-control queues introduced in Phase 1. */
    public void setQueueDepth(Operation operation, int depth) {
        queueDepths.get(operation).set(Math.max(0, depth));
    }

    public static final class Sample {
        private final Operation operation;
        private final AtomicBoolean finished = new AtomicBoolean();

        private Sample(Operation operation) {
            this.operation = operation;
        }

        Operation operation() {
            return operation;
        }

        boolean finishOnce() {
            return finished.compareAndSet(false, true);
        }
    }
}
