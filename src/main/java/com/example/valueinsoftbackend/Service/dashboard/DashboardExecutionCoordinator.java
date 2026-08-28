package com.example.valueinsoftbackend.Service.dashboard;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Process-wide bounds for dashboard database fan-out. The executor queue is deliberately
 * small so concurrent dashboard requests cannot retain an unbounded graph of futures,
 * request DTOs and query results while also exhausting Hikari.
 */
@Component
public class DashboardExecutionCoordinator {

    private static final AtomicInteger THREAD_SEQUENCE = new AtomicInteger(1);

    private final ThreadPoolExecutor executor;
    private final Semaphore requestSlots;
    private final long admissionWaitNanos;
    private final MeterRegistry meters;
    private final TransactionTemplate dashboardReadTransaction;
    private final AtomicInteger activeRequests = new AtomicInteger();
    private final AtomicInteger waitingRequests = new AtomicInteger();
    private final Counter acceptedRequests;
    private final Counter rejectedRequests;
    private final Counter rejectedTasks;

    @Autowired
    public DashboardExecutionCoordinator(
            @Value("${vls.dashboard.execution.threads:2}") int threads,
            @Value("${vls.dashboard.execution.queue-capacity:8}") int queueCapacity,
            @Value("${vls.dashboard.execution.concurrent-requests:2}") int concurrentRequests,
            @Value("${vls.dashboard.execution.admission-wait-millis:250}") long admissionWaitMillis,
            @Value("${vls.dashboard.execution.statement-timeout-seconds:10}") int statementTimeoutSeconds,
            PlatformTransactionManager transactionManager,
            MeterRegistry meters) {
        this(threads, queueCapacity, concurrentRequests,
                Duration.ofMillis(Math.max(0, admissionWaitMillis)), meters,
                transactionManager, statementTimeoutSeconds);
    }

    DashboardExecutionCoordinator(int threads, int queueCapacity, int concurrentRequests,
                                  Duration admissionWait, MeterRegistry meters) {
        this(threads, queueCapacity, concurrentRequests, admissionWait, meters, null, 0);
    }

    DashboardExecutionCoordinator(int threads, int queueCapacity, int concurrentRequests,
                                  Duration admissionWait, MeterRegistry meters,
                                  PlatformTransactionManager transactionManager,
                                  int statementTimeoutSeconds) {
        int boundedThreads = Math.max(1, Math.min(2, threads));
        int boundedQueue = Math.max(1, queueCapacity);
        this.requestSlots = new Semaphore(Math.max(1, concurrentRequests), true);
        this.admissionWaitNanos = Math.max(0, admissionWait.toNanos());
        this.meters = meters;
        if (transactionManager == null || statementTimeoutSeconds <= 0) {
            this.dashboardReadTransaction = null;
        } else {
            this.dashboardReadTransaction = new TransactionTemplate(transactionManager);
            this.dashboardReadTransaction.setReadOnly(true);
            this.dashboardReadTransaction.setTimeout(Math.max(1, statementTimeoutSeconds));
        }
        this.executor = new ThreadPoolExecutor(
                boundedThreads,
                boundedThreads,
                0,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(boundedQueue),
                dashboardThreadFactory(),
                new ThreadPoolExecutor.AbortPolicy()
        );
        Gauge.builder("vls.dashboard.requests.active", activeRequests, AtomicInteger::get)
                .description("Dashboard requests currently admitted to database fan-out")
                .register(meters);
        Gauge.builder("vls.dashboard.requests.waiting", waitingRequests, AtomicInteger::get)
                .description("Dashboard requests waiting briefly for admission")
                .register(meters);
        Gauge.builder("vls.dashboard.executor.active", executor, ThreadPoolExecutor::getActiveCount)
                .description("Dashboard database tasks currently running")
                .register(meters);
        Gauge.builder("vls.dashboard.executor.queued", executor,
                        value -> value.getQueue().size())
                .description("Dashboard database tasks retained in the bounded queue")
                .register(meters);
        acceptedRequests = requestCounter("accepted");
        rejectedRequests = requestCounter("rejected");
        rejectedTasks = Counter.builder("vls.dashboard.tasks.rejected")
                .description("Dashboard section tasks rejected by the bounded executor")
                .register(meters);
    }

    public RequestLease acquireRequest() {
        waitingRequests.incrementAndGet();
        boolean acquired;
        try {
            acquired = requestSlots.tryAcquire(admissionWaitNanos, TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            acquired = false;
        } finally {
            waitingRequests.decrementAndGet();
        }

        if (!acquired) {
            rejectedRequests.increment();
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "DASHBOARD_BUSY",
                    "Dashboard capacity is busy. Try again shortly."
            );
        }
        activeRequests.incrementAndGet();
        acceptedRequests.increment();
        return new RequestLease(this);
    }

    public <T> DashboardTask<T> submit(String section, Callable<T> work) {
        String metricSection = metricSection(section);
        CompletableFuture<T> completion = new CompletableFuture<>();
        AtomicReference<Future<?>> submitted = new AtomicReference<>();
        Timer.Sample sample = Timer.start(meters);
        AtomicBoolean recorded = new AtomicBoolean();

        completion.whenComplete((ignored, failure) -> {
            if (!recorded.compareAndSet(false, true)) {
                return;
            }
            String outcome = failure == null ? "success"
                    : completion.isCancelled() || failure instanceof CancellationException
                    ? "cancelled" : "failure";
            sample.stop(Timer.builder("vls.dashboard.tasks.duration")
                    .tags("section", metricSection, "outcome", outcome)
                    .description("Dashboard section task execution and queue duration")
                    .register(meters));
        });

        try {
            Future<?> future = executor.submit(() -> {
                try {
                    completion.complete(executeWork(work));
                } catch (Throwable failure) {
                    completion.completeExceptionally(failure);
                }
            });
            submitted.set(future);
            if (completion.isCancelled()) {
                future.cancel(true);
            }
        } catch (RejectedExecutionException rejected) {
            rejectedTasks.increment();
            completion.completeExceptionally(rejected);
        }

        return new DashboardTask<>(completion, submitted, System.nanoTime());
    }

    /**
     * Applies the same read-only JDBC deadline to a section that intentionally stays on the
     * request thread. This avoids adding more executor tasks while keeping every dashboard
     * statement bounded.
     */
    public <T> T executeInline(String section, Callable<T> work) {
        String metricSection = metricSection(section);
        Timer.Sample sample = Timer.start(meters);
        try {
            T result = executeWork(work);
            sample.stop(taskTimer(metricSection, "success"));
            return result;
        } catch (RuntimeException | Error failure) {
            sample.stop(taskTimer(metricSection, "failure"));
            throw failure;
        } catch (Exception checked) {
            sample.stop(taskTimer(metricSection, "failure"));
            throw new DashboardTaskException("Dashboard section failed", checked);
        }
    }

    private <T> T executeWork(Callable<T> work) throws Exception {
        if (dashboardReadTransaction == null) {
            return work.call();
        }
        try {
            return dashboardReadTransaction.execute(status -> {
                try {
                    return work.call();
                } catch (RuntimeException | Error failure) {
                    throw failure;
                } catch (Exception checked) {
                    throw new CheckedDashboardTaskException(checked);
                }
            });
        } catch (CheckedDashboardTaskException wrapped) {
            throw wrapped.checked;
        }
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    int activeRequestCount() {
        return activeRequests.get();
    }

    int queueSize() {
        return executor.getQueue().size();
    }

    private void releaseRequest() {
        activeRequests.decrementAndGet();
        requestSlots.release();
    }

    private Counter requestCounter(String outcome) {
        return Counter.builder("vls.dashboard.requests")
                .tag("outcome", outcome)
                .description("Accepted and rejected dashboard requests")
                .register(meters);
    }

    private Timer taskTimer(String section, String outcome) {
        return Timer.builder("vls.dashboard.tasks.duration")
                .tags("section", section, "outcome", outcome)
                .description("Dashboard section task execution and queue duration")
                .register(meters);
    }

    private static ThreadFactory dashboardThreadFactory() {
        return runnable -> {
            Thread thread = new Thread(runnable,
                    "dashboard-query-" + THREAD_SEQUENCE.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
    }

    private static String metricSection(String section) {
        if (section == null || section.isBlank()) {
            return "unknown";
        }
        return section.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "_");
    }

    public static final class RequestLease implements AutoCloseable {
        private final DashboardExecutionCoordinator owner;
        private final AtomicBoolean closed = new AtomicBoolean();

        private RequestLease(DashboardExecutionCoordinator owner) {
            this.owner = owner;
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                owner.releaseRequest();
            }
        }
    }

    public static final class DashboardTask<T> {
        private final CompletableFuture<T> completion;
        private final AtomicReference<Future<?>> submitted;
        private final long submittedAtNanos;

        private DashboardTask(CompletableFuture<T> completion,
                              AtomicReference<Future<?>> submitted,
                              long submittedAtNanos) {
            this.completion = completion;
            this.submitted = submitted;
            this.submittedAtNanos = submittedAtNanos;
        }

        public T await(Duration maximumDuration) {
            long elapsed = Math.max(0, System.nanoTime() - submittedAtNanos);
            long remaining = Math.max(0, maximumDuration.toNanos() - elapsed);
            try {
                return completion.get(remaining, TimeUnit.NANOSECONDS);
            } catch (TimeoutException timeout) {
                cancel();
                throw new DashboardTaskException("Dashboard section timed out", timeout);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                cancel();
                throw new DashboardTaskException("Dashboard section was interrupted", interrupted);
            } catch (CancellationException cancelled) {
                throw new DashboardTaskException("Dashboard section was cancelled", cancelled);
            } catch (ExecutionException failed) {
                Throwable cause = failed.getCause() == null ? failed : failed.getCause();
                throw new DashboardTaskException("Dashboard section failed", cause);
            }
        }

        public void cancel() {
            completion.cancel(true);
            Future<?> future = submitted.get();
            if (future != null) {
                future.cancel(true);
            }
        }
    }

    public static final class DashboardTaskException extends RuntimeException {
        private DashboardTaskException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private static final class CheckedDashboardTaskException extends RuntimeException {
        private final Exception checked;

        private CheckedDashboardTaskException(Exception checked) {
            super(checked);
            this.checked = checked;
        }
    }
}
