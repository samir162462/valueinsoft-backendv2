package com.example.valueinsoftbackend.reporting.anomaly;

import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.Model.Company;
import com.example.valueinsoftbackend.Service.operations.DatabaseQuietHoursPolicy;
import com.example.valueinsoftbackend.fx.repository.FxSchedulerLockRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Nightly anomaly detection across every tenant.
 *
 * <h2>Not {@code @Scheduled}, and off by default — same reasons as the fact refresh</h2>
 * This application has no global {@code @EnableScheduling}: every
 * {@code @Scheduled} method in the codebase is inert on purpose so PostgreSQL
 * can suspend while the app is idle. So this brings its own single-thread
 * scheduler, exactly like {@code ReportFactRefreshJob} and
 * {@code AttendanceAutoCloseJob}, and stays opt-in:
 *
 * <pre>
 * vls.reporting.anomaly.scheduler-enabled=true
 * vls.reporting.anomaly.trailing-days=3
 * </pre>
 *
 * <h2>Why a trailing window rather than just yesterday</h2>
 * Two reasons, and both are ordinary rather than theoretical: a night the job
 * did not run must not become a permanent blind spot, and a day's KPI row can
 * legitimately be rebuilt later when a late offline batch lands — which means
 * yesterday's verdict deserves revisiting. Detection is idempotent, so
 * re-running a day updates its flags instead of duplicating them.
 *
 * <h2>Ordering</h2>
 * Runs after the fact refresh window by default. Detecting against KPI rows
 * that have not been rebuilt yet would compare today's partial data against a
 * complete history and flag a drop that is not real.
 */
@Component
@ConditionalOnProperty(name = "vls.reporting.anomaly.scheduler-enabled", havingValue = "true")
@Slf4j
public class AnomalyDetectionJob implements SmartLifecycle {

    private static final String LOCK_NAME = "reporting-anomaly-detection";

    private final DbCompany dbCompany;
    private final AnomalyDetectionService detectionService;
    private final FxSchedulerLockRepository lockRepository;
    private final DatabaseQuietHoursPolicy quietHoursPolicy;

    private final long intervalMs;
    private final int trailingDays;
    private final ZoneId zone;
    private final String instanceId;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private ThreadPoolTaskScheduler scheduler;
    private ScheduledFuture<?> sweep;

    public AnomalyDetectionJob(DbCompany dbCompany,
                               AnomalyDetectionService detectionService,
                               FxSchedulerLockRepository lockRepository,
                               DatabaseQuietHoursPolicy quietHoursPolicy,
                               @Value("${vls.reporting.anomaly.interval-ms:86400000}") long intervalMs,
                               @Value("${vls.reporting.anomaly.trailing-days:3}") int trailingDays,
                               @Value("${vls.reporting.anomaly.zone:Africa/Cairo}") String zoneId) {
        this.dbCompany = dbCompany;
        this.detectionService = detectionService;
        this.lockRepository = lockRepository;
        this.quietHoursPolicy = quietHoursPolicy;
        this.intervalMs = Math.max(600_000L, intervalMs);
        this.trailingDays = Math.max(1, trailingDays);
        this.zone = ZoneId.of(zoneId);
        this.instanceId = System.getProperty("vls.instance.id", "jvm-" + ProcessHandle.current().pid());
    }

    @Override
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("report-anomaly-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(60);
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.initialize();

        // Offset the first pass so a cold start does not run detection at the
        // same moment as every other lifecycle job.
        sweep = scheduler.scheduleWithFixedDelay(
                this::detectAllTenants,
                Instant.now().plusSeconds(300),
                Duration.ofMillis(intervalMs));

        log.info("Anomaly detection started (every {}ms, trailing {} day(s))", intervalMs, trailingDays);
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        if (sweep != null) {
            // false: let an in-flight sweep finish rather than interrupting it
            // mid-tenant.
            sweep.cancel(false);
            sweep = null;
        }
        if (scheduler != null) {
            scheduler.shutdown();
        }
        log.info("Anomaly detection stopped");
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    /** Start after the context is ready, stop before datasources close. */
    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 100;
    }

    void detectAllTenants() {
        if (!quietHoursPolicy.tryAcquireBackgroundExecution(LOCK_NAME)) {
            return;
        }
        // Detection writes, and two instances writing the same rows would just
        // double the load on a database that is also serving checkout.
        if (!lockRepository.tryAcquire(LOCK_NAME, instanceId, Duration.ofHours(2))) {
            log.debug("Anomaly detection skipped, lock held elsewhere");
            return;
        }

        long startedAt = System.currentTimeMillis();
        int tenants = 0;
        int flagged = 0;

        try {
            List<Company> companies;
            try {
                companies = dbCompany.getAllCompanies();
            } catch (RuntimeException e) {
                log.warn("Anomaly detection could not list companies: {}", e.getMessage());
                return;
            }

            LocalDate today = LocalDate.now(zone);
            // Yesterday backwards: today is still accumulating and would be
            // flagged as a collapse every single morning.
            LocalDate to = today.minusDays(1);
            LocalDate from = to.minusDays(trailingDays - 1L);

            for (Company company : companies) {
                if (!running.get()) {
                    log.info("Anomaly detection interrupted by shutdown after {} tenant(s)", tenants);
                    break;
                }
                int companyId = company.getCompanyId();
                if (companyId <= 0) {
                    continue;
                }
                try {
                    flagged += detectionService.detectWindow(companyId, from, to);
                    tenants++;
                } catch (RuntimeException e) {
                    log.warn("Anomaly detection failed companyId={} reason={}", companyId, e.getMessage());
                }
            }

            log.info("Anomaly detection finished window={}..{} tenants={} flagged={} elapsedMs={}",
                    from, to, tenants, flagged, System.currentTimeMillis() - startedAt);
        } finally {
            lockRepository.release(LOCK_NAME, instanceId);
        }
    }
}
