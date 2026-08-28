package com.example.valueinsoftbackend.Service.hr;

import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.Model.Company;
import com.example.valueinsoftbackend.Service.HRService;
import com.example.valueinsoftbackend.Service.operations.DatabaseQuietHoursPolicy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Background sweep that retires attendance sessions nobody ever clocked out of.
 *
 * <p><strong>Why this is opt-in and why it does not use {@code @Scheduled}.</strong> This
 * application has no global {@code @EnableScheduling} — every {@code @Scheduled} method in the
 * codebase is inert on purpose, which is what allows PostgreSQL to suspend while the app is
 * idle. Adding one here would either do nothing, or, if scheduling were switched on, wake every
 * other dormant job at once. So this brings its own single-thread scheduler and registers only
 * itself, exactly like the notification module does.
 *
 * <p>It stays <em>disabled by default</em> because a periodic query keeps an otherwise idle
 * database awake. With it off, {@code HRService} still closes expired sessions on every
 * attendance status read — per employee, and tenant-wide at most every 15 minutes — so the
 * 18-hour ceiling is enforced without any idle polling. Enable this only where sessions must be
 * closed on a fixed clock even when nobody is using the system:
 *
 * <pre>
 * hr.attendance.auto-close.scheduler-enabled=true
 * hr.attendance.auto-close.interval-ms=900000
 * </pre>
 */
@Component
@ConditionalOnProperty(name = "hr.attendance.auto-close.scheduler-enabled", havingValue = "true")
@Slf4j
public class AttendanceAutoCloseJob implements SmartLifecycle {

    private final DbCompany dbCompany;
    private final HRService hrService;
    private final DatabaseQuietHoursPolicy quietHoursPolicy;
    private final long intervalMs;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private ThreadPoolTaskScheduler scheduler;
    private ScheduledFuture<?> sweep;

    public AttendanceAutoCloseJob(DbCompany dbCompany,
                                  HRService hrService,
                                  DatabaseQuietHoursPolicy quietHoursPolicy,
                                  @Value("${hr.attendance.auto-close.interval-ms:900000}") long intervalMs) {
        this.dbCompany = dbCompany;
        this.hrService = hrService;
        this.quietHoursPolicy = quietHoursPolicy;
        this.intervalMs = intervalMs;
    }

    @Override
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("attendance-auto-close-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(20);
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.initialize();
        sweep = scheduler.scheduleWithFixedDelay(
                this::sweepAllTenants,
                Instant.now().plusMillis(intervalMs),
                Duration.ofMillis(intervalMs));
        log.info("Attendance auto-close sweep started (every {}ms)", intervalMs);
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        if (sweep != null) {
            // false: let an in-flight sweep finish rather than interrupting mid-write.
            sweep.cancel(false);
            sweep = null;
        }
        if (scheduler != null) {
            scheduler.shutdown();
        }
        log.info("Attendance auto-close sweep stopped");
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

    void sweepAllTenants() {
        if (!quietHoursPolicy.tryAcquireBackgroundExecution("attendance-auto-close")) {
            return;
        }
        List<Company> companies;
        try {
            companies = dbCompany.getAllCompanies();
        } catch (RuntimeException exception) {
            log.warn("Attendance auto-close could not list companies reason={}", exception.getMessage());
            return;
        }
        int closed = 0;
        for (Company company : companies) {
            int companyId = company.getCompanyId();
            if (companyId <= 0) {
                continue;
            }
            try {
                closed += hrService.closeExpiredAttendanceSessions(companyId);
            } catch (RuntimeException exception) {
                // A tenant without the HR schema provisioned is expected; keep sweeping.
                log.debug("Attendance auto-close skipped companyId={} reason={}", companyId, exception.getMessage());
            }
        }
        if (closed > 0) {
            log.info("Attendance auto-close closed {} expired session(s)", closed);
        }
    }
}
