package com.example.valueinsoftbackend.Service.dashboard;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DashboardExecutionCoordinatorTest {

    private DashboardExecutionCoordinator coordinator;

    @AfterEach
    void shutdown() {
        if (coordinator != null) {
            coordinator.shutdown();
        }
    }

    @Test
    void boundsExecutorQueueAndRejectsExcessSectionWithoutGrowingIt() throws Exception {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        coordinator = new DashboardExecutionCoordinator(1, 1, 1, Duration.ZERO, meters);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch running = new CountDownLatch(1);

        var first = coordinator.submit("kpis", () -> {
            running.countDown();
            release.await();
            return "first";
        });
        assertTrue(running.await(1, TimeUnit.SECONDS));
        var queued = coordinator.submit("charts", () -> "queued");
        var rejected = coordinator.submit("alerts", () -> "rejected");

        assertEquals(1, coordinator.queueSize());
        assertThrows(DashboardExecutionCoordinator.DashboardTaskException.class,
                () -> rejected.await(Duration.ofSeconds(1)));
        assertEquals(1.0, meters.get("vls.dashboard.tasks.rejected").counter().count());

        release.countDown();
        assertEquals("first", first.await(Duration.ofSeconds(1)));
        assertEquals("queued", queued.await(Duration.ofSeconds(1)));
    }

    @Test
    void timesOutAndInterruptsUnderlyingWork() throws Exception {
        coordinator = new DashboardExecutionCoordinator(
                1, 1, 1, Duration.ZERO, new SimpleMeterRegistry());
        CountDownLatch interrupted = new CountDownLatch(1);

        var task = coordinator.submit("kpis", () -> {
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException expected) {
                interrupted.countDown();
                throw expected;
            }
            return "late";
        });

        assertThrows(DashboardExecutionCoordinator.DashboardTaskException.class,
                () -> task.await(Duration.ofMillis(50)));
        assertTrue(interrupted.await(1, TimeUnit.SECONDS));
    }

    @Test
    void fairRequestPermitRejectsConcurrentRequestAndReleasesExactlyOnce() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        coordinator = new DashboardExecutionCoordinator(1, 1, 1, Duration.ZERO, meters);

        var lease = coordinator.acquireRequest();
        ApiException busy = assertThrows(ApiException.class, coordinator::acquireRequest);
        assertEquals("DASHBOARD_BUSY", busy.getCode());
        assertEquals(1, coordinator.activeRequestCount());

        lease.close();
        lease.close();
        assertEquals(0, coordinator.activeRequestCount());

        try (var next = coordinator.acquireRequest()) {
            assertEquals(1, coordinator.activeRequestCount());
        }
        assertEquals(1.0,
                meters.get("vls.dashboard.requests").tag("outcome", "rejected").counter().count());
    }

    @Test
    void executesProviderWorkInsideReadOnlyTimedTransaction() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:dashboard-executor;DB_CLOSE_DELAY=-1");
        coordinator = new DashboardExecutionCoordinator(
                1,
                1,
                1,
                Duration.ZERO,
                new SimpleMeterRegistry(),
                new DataSourceTransactionManager(dataSource),
                10
        );

        var task = coordinator.submit("kpis", () ->
                TransactionSynchronizationManager.isActualTransactionActive()
                        && TransactionSynchronizationManager.isCurrentTransactionReadOnly());

        assertTrue(task.await(Duration.ofSeconds(1)));
        assertTrue(coordinator.executeInline("profit_summary", () ->
                TransactionSynchronizationManager.isActualTransactionActive()
                        && TransactionSynchronizationManager.isCurrentTransactionReadOnly()));
    }
}
