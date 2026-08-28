package com.example.valueinsoftbackend.Service.operations;

import com.example.valueinsoftbackend.ExceptionPack.HeavyOperationBusyException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Process-local admission control for operations whose temporary allocations can otherwise
 * multiply into an out-of-memory restart. A lease is held through the entire response stream.
 */
@Component
public class HeavyOperationAdmissionController {

    public enum Operation {
        IMPORT("import"),
        PDF("pdf"),
        XLSX("xlsx"),
        CSV("csv");

        private final String tag;

        Operation(String tag) {
            this.tag = tag;
        }
    }

    private final boolean enabled;
    private final int queueLimit;
    private final int perCompanyLimit;
    private final long waitNanos;
    private final long retryAfterSeconds;
    private final Semaphore activeSlots;
    private final AtomicInteger waitingTotal = new AtomicInteger();
    private final Map<Integer, Integer> companyInFlight = new ConcurrentHashMap<>();
    private final Map<Operation, AtomicInteger> activeByOperation = new EnumMap<>(Operation.class);
    private final Map<Operation, AtomicInteger> queuedByOperation = new EnumMap<>(Operation.class);
    private final Map<Operation, Counter> acceptedCounters = new EnumMap<>(Operation.class);
    private final Map<Operation, Counter> rejectedCounters = new EnumMap<>(Operation.class);
    private final Map<Operation, Timer> acceptedWaitTimers = new EnumMap<>(Operation.class);
    private final Map<Operation, Timer> rejectedWaitTimers = new EnumMap<>(Operation.class);
    private final Map<Operation, Timer> successTimers = new EnumMap<>(Operation.class);
    private final Map<Operation, Timer> failureTimers = new EnumMap<>(Operation.class);
    private final Map<Operation, DistributionSummary> outputBytes = new EnumMap<>(Operation.class);
    private final MeterRegistry meterRegistry;

    @Autowired
    public HeavyOperationAdmissionController(
            @Value("${vls.heavy-operation.enabled:true}") boolean enabled,
            @Value("${vls.heavy-operation.active-limit:1}") int activeLimit,
            @Value("${vls.heavy-operation.queue-limit:2}") int queueLimit,
            @Value("${vls.heavy-operation.wait-seconds:3}") long waitSeconds,
            @Value("${vls.heavy-operation.retry-after-seconds:15}") long retryAfterSeconds,
            @Value("${vls.heavy-operation.per-company-limit:1}") int perCompanyLimit,
            MeterRegistry meterRegistry) {
        this(enabled, activeLimit, queueLimit, Duration.ofSeconds(Math.max(0, waitSeconds)),
                retryAfterSeconds, perCompanyLimit, meterRegistry);
    }

    HeavyOperationAdmissionController(boolean enabled, int activeLimit, int queueLimit,
                                      Duration wait, long retryAfterSeconds, int perCompanyLimit,
                                      MeterRegistry meterRegistry) {
        this.enabled = enabled;
        this.queueLimit = Math.max(0, queueLimit);
        this.perCompanyLimit = Math.max(1, perCompanyLimit);
        this.waitNanos = Math.max(0, wait.toNanos());
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
        this.activeSlots = new Semaphore(Math.max(1, activeLimit), true);
        this.meterRegistry = meterRegistry;
        registerMetrics(meterRegistry);
    }

    public Lease acquire(Integer companyId, Operation operation) {
        if (!enabled) {
            return Lease.noop();
        }

        int companyKey = companyId == null ? Integer.MIN_VALUE : companyId;
        long waitStarted = System.nanoTime();
        if (!reserveCompany(companyKey)) {
            reject(companyKey, operation, waitStarted);
        }

        try {
            if (activeSlots.tryAcquire(0, TimeUnit.NANOSECONDS)) {
                return accepted(companyKey, operation, waitStarted);
            }

            if (!reserveQueuePosition(operation)) {
                reject(companyKey, operation, waitStarted);
            }

            boolean acquired;
            try {
                acquired = activeSlots.tryAcquire(waitNanos, TimeUnit.NANOSECONDS);
            } finally {
                waitingTotal.decrementAndGet();
                queuedByOperation.get(operation).decrementAndGet();
            }

            if (!acquired) {
                reject(companyKey, operation, waitStarted);
            }
            return accepted(companyKey, operation, waitStarted);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            reject(companyKey, operation, waitStarted);
            throw new IllegalStateException("unreachable");
        } catch (RuntimeException | Error failure) {
            if (!(failure instanceof HeavyOperationBusyException)) {
                releaseCompany(companyKey);
            }
            throw failure;
        }
    }

    public <T> T execute(Integer companyId, Operation operation, Supplier<T> work) {
        Lease lease = acquire(companyId, operation);
        try {
            T result = work.get();
            long bytes = result instanceof byte[] values ? values.length : 0;
            lease.succeed(bytes);
            return result;
        } catch (RuntimeException | Error failure) {
            lease.fail(0);
            throw failure;
        }
    }

    public StreamingResponseBody stream(Integer companyId, Operation operation, StreamWriter writer) {
        return stream(acquire(companyId, operation), writer);
    }

    public StreamingResponseBody stream(Lease lease, StreamWriter writer) {
        return outputStream -> {
            CountingOutputStream counting = new CountingOutputStream(outputStream);
            try {
                writer.write(counting);
                lease.succeed(counting.bytesWritten());
            } catch (IOException | RuntimeException | Error failure) {
                lease.fail(counting.bytesWritten());
                throw failure;
            }
        };
    }

    private Lease accepted(int companyId, Operation operation, long waitStarted) {
        acceptedCounters.get(operation).increment();
        acceptedWaitTimers.get(operation).record(System.nanoTime() - waitStarted, TimeUnit.NANOSECONDS);
        activeByOperation.get(operation).incrementAndGet();
        return new Lease(this, companyId, operation, Timer.start(meterRegistry));
    }

    private void reject(int companyId, Operation operation, long waitStarted) {
        releaseCompany(companyId);
        rejectedCounters.get(operation).increment();
        rejectedWaitTimers.get(operation).record(System.nanoTime() - waitStarted, TimeUnit.NANOSECONDS);
        throw new HeavyOperationBusyException(retryAfterSeconds);
    }

    private boolean reserveQueuePosition(Operation operation) {
        while (true) {
            int current = waitingTotal.get();
            if (current >= queueLimit) {
                return false;
            }
            if (waitingTotal.compareAndSet(current, current + 1)) {
                queuedByOperation.get(operation).incrementAndGet();
                return true;
            }
        }
    }

    private boolean reserveCompany(int companyId) {
        AtomicBoolean reserved = new AtomicBoolean();
        companyInFlight.compute(companyId, (ignored, current) -> {
            int count = current == null ? 0 : current;
            if (count >= perCompanyLimit) {
                return current;
            }
            reserved.set(true);
            return count + 1;
        });
        return reserved.get();
    }

    private void releaseCompany(int companyId) {
        companyInFlight.computeIfPresent(companyId,
                (ignored, current) -> current <= 1 ? null : current - 1);
    }

    int queuedCount() {
        return waitingTotal.get();
    }

    int activeCount() {
        return activeByOperation.values().stream().mapToInt(AtomicInteger::get).sum();
    }

    private void finish(Lease lease, boolean success, long bytes) {
        if (!lease.finished.compareAndSet(false, true)) {
            return;
        }
        activeByOperation.get(lease.operation).decrementAndGet();
        activeSlots.release();
        releaseCompany(lease.companyId);
        lease.executionSample.stop(success ? successTimers.get(lease.operation) : failureTimers.get(lease.operation));
        outputBytes.get(lease.operation).record(Math.max(0, bytes));
    }

    private void registerMetrics(MeterRegistry registry) {
        for (Operation operation : Operation.values()) {
            AtomicInteger active = new AtomicInteger();
            activeByOperation.put(operation, active);
            Gauge.builder("vls.heavy.operation.active", active, AtomicInteger::get)
                    .tag("operation", operation.tag)
                    .description("Memory-intensive operations currently executing")
                    .register(registry);

            AtomicInteger queued = new AtomicInteger();
            queuedByOperation.put(operation, queued);
            Gauge.builder("vls.heavy.operation.queued", queued, AtomicInteger::get)
                    .tag("operation", operation.tag)
                    .description("Memory-intensive operations waiting for admission")
                    .register(registry);

            acceptedCounters.put(operation, operationCounter(registry, operation, "accepted"));
            rejectedCounters.put(operation, operationCounter(registry, operation, "rejected"));
            acceptedWaitTimers.put(operation, waitTimer(registry, operation, "accepted"));
            rejectedWaitTimers.put(operation, waitTimer(registry, operation, "rejected"));
            successTimers.put(operation, executionTimer(registry, operation, "success"));
            failureTimers.put(operation, executionTimer(registry, operation, "failure"));
            outputBytes.put(operation, DistributionSummary.builder("vls.heavy.operation.output.bytes")
                    .tag("operation", operation.tag)
                    .baseUnit("bytes")
                    .description("Bytes produced by admitted memory-intensive operations")
                    .register(registry));
        }
    }

    private Counter operationCounter(MeterRegistry registry, Operation operation, String outcome) {
        return Counter.builder("vls.heavy.operation.requests")
                .tags("operation", operation.tag, "outcome", outcome)
                .description("Accepted and rejected memory-intensive operations")
                .register(registry);
    }

    private Timer waitTimer(MeterRegistry registry, Operation operation, String outcome) {
        return Timer.builder("vls.heavy.operation.queue.wait")
                .tags("operation", operation.tag, "outcome", outcome)
                .description("Time spent waiting for memory-intensive operation admission")
                .register(registry);
    }

    private Timer executionTimer(MeterRegistry registry, Operation operation, String outcome) {
        return Timer.builder("vls.heavy.operation.duration")
                .tags("operation", operation.tag, "outcome", outcome)
                .description("Execution time of admitted memory-intensive operations")
                .register(registry);
    }

    @FunctionalInterface
    public interface StreamWriter {
        void write(OutputStream outputStream) throws IOException;
    }

    public static final class Lease implements AutoCloseable {
        private final HeavyOperationAdmissionController owner;
        private final int companyId;
        private final Operation operation;
        private final Timer.Sample executionSample;
        private final AtomicBoolean finished = new AtomicBoolean();

        private Lease(HeavyOperationAdmissionController owner, int companyId,
                      Operation operation, Timer.Sample executionSample) {
            this.owner = owner;
            this.companyId = companyId;
            this.operation = operation;
            this.executionSample = executionSample;
        }

        private static Lease noop() {
            return new Lease(null, 0, null, null);
        }

        public void succeed(long bytes) {
            if (owner == null) {
                finished.set(true);
                return;
            }
            owner.finish(this, true, bytes);
        }

        public void fail(long bytes) {
            if (owner == null) {
                finished.set(true);
                return;
            }
            owner.finish(this, false, bytes);
        }

        @Override
        public void close() {
            fail(0);
        }
    }

    private static final class CountingOutputStream extends FilterOutputStream {
        private long bytesWritten;

        private CountingOutputStream(OutputStream delegate) {
            super(delegate);
        }

        long bytesWritten() {
            return bytesWritten;
        }

        @Override
        public void write(int value) throws IOException {
            out.write(value);
            bytesWritten++;
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            out.write(bytes, offset, length);
            bytesWritten += length;
        }
    }
}
