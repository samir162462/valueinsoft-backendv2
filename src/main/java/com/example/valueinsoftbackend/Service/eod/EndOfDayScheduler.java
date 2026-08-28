package com.example.valueinsoftbackend.Service.eod;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The application's single daily end-of-day clock.
 *
 * <p>This intentionally uses its own one-thread scheduler. The application has no global
 * {@code @EnableScheduling}, and enabling it would activate unrelated dormant jobs.
 */
@Component
@ConditionalOnProperty(name = "vls.end-of-day.enabled", havingValue = "true", matchIfMissing = true)
@Slf4j
public class EndOfDayScheduler implements SmartLifecycle {

    private final EndOfDayRunner runner;
    private final String cronExpression;
    private final ZoneId zone;
    private final AtomicBoolean running = new AtomicBoolean(false);

    private ThreadPoolTaskScheduler scheduler;
    private ScheduledFuture<?> scheduledRun;

    public EndOfDayScheduler(EndOfDayRunner runner,
                             @Value("${vls.end-of-day.cron:0 0 3 * * *}") String cronExpression,
                             @Value("${vls.end-of-day.zone:Africa/Cairo}") String zoneId) {
        this.runner = runner;
        this.cronExpression = cronExpression;
        this.zone = ZoneId.of(zoneId);
    }

    @Override
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("end-of-day-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(60);
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.initialize();
        scheduledRun = scheduler.schedule(runner::run, new CronTrigger(cronExpression, zone));
        log.info("End-of-day scheduler started cron={} zone={}", cronExpression, zone);
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        if (scheduledRun != null) {
            scheduledRun.cancel(false);
            scheduledRun = null;
        }
        if (scheduler != null) {
            scheduler.shutdown();
            scheduler = null;
        }
        log.info("End-of-day scheduler stopped");
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 100;
    }
}
