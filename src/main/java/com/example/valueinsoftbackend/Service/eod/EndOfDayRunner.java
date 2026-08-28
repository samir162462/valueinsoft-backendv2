package com.example.valueinsoftbackend.Service.eod;

import com.example.valueinsoftbackend.fx.repository.FxSchedulerLockRepository;
import com.example.valueinsoftbackend.Service.operations.DatabaseQuietHoursPolicy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;

/** Runs every registered EOD check once, isolating failures between checks. */
@Service
@Slf4j
public class EndOfDayRunner {

    private static final String LOCK_NAME = "end-of-day";

    private final List<EndOfDayCheck> checks;
    private final FxSchedulerLockRepository lockRepository;
    private final DatabaseQuietHoursPolicy quietHoursPolicy;
    private final ZoneId zone;
    private final Duration lockTtl;
    private final String instanceId;

    public EndOfDayRunner(List<EndOfDayCheck> checks,
                          FxSchedulerLockRepository lockRepository,
                          DatabaseQuietHoursPolicy quietHoursPolicy,
                          @Value("${vls.end-of-day.zone:Africa/Cairo}") String zoneId,
                          @Value("${vls.end-of-day.lock-ttl-hours:20}") long lockTtlHours) {
        this.checks = checks.stream()
                .sorted(Comparator.comparingInt(EndOfDayCheck::order).thenComparing(EndOfDayCheck::name))
                .toList();
        this.lockRepository = lockRepository;
        this.quietHoursPolicy = quietHoursPolicy;
        this.zone = ZoneId.of(zoneId);
        this.lockTtl = Duration.ofHours(Math.max(1L, lockTtlHours));
        this.instanceId = System.getProperty("vls.instance.id", "jvm-" + ProcessHandle.current().pid());
    }

    public EndOfDayRunSummary run() {
        LocalDate businessDate = LocalDate.now(zone);
        if (!quietHoursPolicy.tryAcquireBackgroundExecution(LOCK_NAME)) {
            log.info("End-of-day run skipped for {} during database quiet hours", businessDate);
            return EndOfDayRunSummary.lockNotAcquired(businessDate, checks.size());
        }
        if (!lockRepository.tryAcquire(LOCK_NAME, instanceId, lockTtl)) {
            log.info("End-of-day run skipped for {} because another instance owns the lock", businessDate);
            return EndOfDayRunSummary.lockNotAcquired(businessDate, checks.size());
        }

        int successful = 0;
        int failed = 0;
        log.info("End-of-day run started for {} with {} check(s)", businessDate, checks.size());
        for (EndOfDayCheck check : checks) {
            long startedAt = System.currentTimeMillis();
            try {
                check.run(businessDate);
                successful++;
                log.info("End-of-day check {} completed in {}ms", check.name(), System.currentTimeMillis() - startedAt);
            } catch (RuntimeException exception) {
                failed++;
                log.error("End-of-day check {} failed for {}", check.name(), businessDate, exception);
            }
        }

        log.info("End-of-day run completed for {} successful={} failed={}", businessDate, successful, failed);
        return new EndOfDayRunSummary(businessDate, true, checks.size(), successful, failed);
    }
}
