package com.example.valueinsoftbackend.reporting.job;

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
 * Keeps the reporting fact tables (Flyway V197) current.
 *
 * <h2>Why this does not use {@code @Scheduled}</h2>
 * This application has no global {@code @EnableScheduling}; every
 * {@code @Scheduled} method in the codebase is inert on purpose, so PostgreSQL
 * can suspend while the app is idle. Adding one here would do nothing today
 * and would wake every other dormant job the moment scheduling was switched
 * on. So this brings its own single-thread scheduler and registers only
 * itself, exactly like {@code AttendanceAutoCloseJob} and the notification
 * module.
 *
 * <h2>Disabled by default, on purpose</h2>
 * Periodic polling keeps an otherwise-idle database awake, which is precisely
 * what the no-global-scheduling decision avoids. Reports remain fully correct
 * with this off: a report definition with {@code data_source_mode = 'fact'}
 * whose watermark is stale falls back to the live {@code rpt_*} views (slower,
 * exact), and the API response reports {@code dataFreshness} either way. Turn
 * it on for tenants where dashboard latency matters:
 *
 * <pre>
 * vls.reporting.facts.scheduler-enabled=true
 * vls.reporting.facts.intraday-interval-ms=900000   # current day, every 15 min
 * vls.reporting.facts.nightly-interval-ms=86400000  # trailing window, daily
 * vls.reporting.facts.trailing-days=7
 * </pre>
 *
 * <h2>Two passes</h2>
 * <ul>
 *   <li><b>Intraday</b> rebuilds today only — cheap, and what makes "sales so
 *       far today" usable.</li>
 *   <li><b>Trailing</b> rebuilds the last N days and repairs the semantic
 *       layer. It exists because offline POS devices import orders days after
 *       the sale (V74–V88) and because a void or return retroactively changes a
 *       past day. Without it the facts would slowly drift from the views.</li>
 * </ul>
 *
 * <h2>Concurrency and failure</h2>
 * Refresh is delete-then-insert per window, so two instances running the same
 * window cannot corrupt data — but they would double the load on a database
 * that is also serving checkout. {@code public.global_scheduler_lock} (V102)
 * elects one runner, reusing the repository the FX scheduler already uses
 * rather than introducing a second locking mechanism. One tenant's failure
 * never stops the others: each is wrapped, logged, and recorded in
 * {@code public.rpt_fact_watermark} with status {@code failed} so a stalled
 * tenant is visible rather than silently serving stale numbers.
 */
@Component
@ConditionalOnProperty(name = "vls.reporting.facts.scheduler-enabled", havingValue = "true")
@Slf4j
public class ReportFactRefreshJob implements SmartLifecycle {

    private static final String INTRADAY_LOCK = "reporting-fact-refresh-intraday";
    private static final String TRAILING_LOCK = "reporting-fact-refresh-trailing";

    private final DbCompany dbCompany;
    private final ReportFactRefreshService refreshService;
    private final FxSchedulerLockRepository lockRepository;
    private final DatabaseQuietHoursPolicy quietHoursPolicy;

    private final long intradayIntervalMs;
    private final long trailingIntervalMs;
    private final int trailingDays;
    private final ZoneId zone;
    private final String instanceId;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private ThreadPoolTaskScheduler scheduler;
    private ScheduledFuture<?> intradayTask;
    private ScheduledFuture<?> trailingTask;

    public ReportFactRefreshJob(DbCompany dbCompany,
                                ReportFactRefreshService refreshService,
                                FxSchedulerLockRepository lockRepository,
                                DatabaseQuietHoursPolicy quietHoursPolicy,
                                @Value("${vls.reporting.facts.intraday-interval-ms:900000}") long intradayIntervalMs,
                                @Value("${vls.reporting.facts.nightly-interval-ms:86400000}") long trailingIntervalMs,
                                @Value("${vls.reporting.facts.trailing-days:7}") int trailingDays,
                                @Value("${vls.reporting.facts.zone:Africa/Cairo}") String zoneId) {
        this.dbCompany = dbCompany;
        this.refreshService = refreshService;
        this.lockRepository = lockRepository;
        this.quietHoursPolicy = quietHoursPolicy;
        this.intradayIntervalMs = Math.max(60_000L, intradayIntervalMs);
        this.trailingIntervalMs = Math.max(600_000L, trailingIntervalMs);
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
        scheduler.setThreadNamePrefix("report-fact-refresh-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(60);
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.initialize();

        intradayTask = scheduler.scheduleWithFixedDelay(
                this::refreshCurrentDay,
                Instant.now().plusMillis(intradayIntervalMs),
                Duration.ofMillis(intradayIntervalMs));

        // Offset the first trailing pass so it never collides with the first
        // intraday pass on a cold start.
        trailingTask = scheduler.scheduleWithFixedDelay(
                this::refreshTrailingWindow,
                Instant.now().plusMillis(intradayIntervalMs + 60_000L),
                Duration.ofMillis(trailingIntervalMs));

        log.info("Reporting fact refresh started (intraday every {}ms, trailing {} day(s) every {}ms)",
                intradayIntervalMs, trailingDays, trailingIntervalMs);
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        // false: let an in-flight refresh finish rather than interrupting a
        // delete-then-insert halfway through a window.
        if (intradayTask != null) {
            intradayTask.cancel(false);
            intradayTask = null;
        }
        if (trailingTask != null) {
            trailingTask.cancel(false);
            trailingTask = null;
        }
        if (scheduler != null) {
            scheduler.shutdown();
        }
        log.info("Reporting fact refresh stopped");
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    /** Start after the rest of the context is ready, stop before datasources close. */
    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 100;
    }

    void refreshCurrentDay() {
        LocalDate today = LocalDate.now(zone);
        runGuarded(INTRADAY_LOCK, Duration.ofMillis(intradayIntervalMs), today, today, false);
    }

    void refreshTrailingWindow() {
        LocalDate today = LocalDate.now(zone);
        runGuarded(TRAILING_LOCK, Duration.ofHours(2), today.minusDays(trailingDays), today, true);
    }

    private void runGuarded(String lockName,
                            Duration lockTtl,
                            LocalDate from,
                            LocalDate to,
                            boolean repairObjects) {
        if (!quietHoursPolicy.tryAcquireBackgroundExecution(lockName)) {
            return;
        }
        if (!lockRepository.tryAcquire(lockName, instanceId, lockTtl)) {
            log.debug("Reporting fact refresh skipped, lock {} held elsewhere", lockName);
            return;
        }

        long startedAt = System.currentTimeMillis();
        int succeeded = 0;
        int failed = 0;
        long rows = 0;

        try {
            List<Company> companies;
            try {
                companies = dbCompany.getAllCompanies();
            } catch (RuntimeException e) {
                log.warn("Reporting fact refresh could not list companies reason={}", e.getMessage());
                return;
            }

            for (Company company : companies) {
                if (!running.get()) {
                    log.info("Reporting fact refresh interrupted by shutdown after {} tenant(s)", succeeded);
                    break;
                }
                int companyId = company.getCompanyId();
                if (companyId <= 0) {
                    continue;
                }
                try {
                    if (repairObjects) {
                        refreshService.ensureTenantObjects(companyId);
                    }
                    rows += refreshService.refreshTenant(companyId, from, to);
                    succeeded++;
                } catch (RuntimeException e) {
                    failed++;
                    log.warn("Reporting fact refresh failed companyId={} window={}..{} reason={}",
                            companyId, from, to, e.getMessage());
                    refreshService.markFailed(companyId, "rpt_refresh_all_facts", from, to, e.getMessage());
                }
            }

            log.info("Reporting fact refresh [{}] window={}..{} ok={} failed={} rows={} elapsedMs={}",
                    lockName, from, to, succeeded, failed, rows, System.currentTimeMillis() - startedAt);
        } finally {
            lockRepository.release(lockName, instanceId);
        }
    }
}
