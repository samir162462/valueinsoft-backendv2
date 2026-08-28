package com.example.valueinsoftbackend.Service.operations;

import com.example.valueinsoftbackend.Config.DatabaseQuietHoursProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared guard used before any application-owned periodic database workload.
 * It never gates request threads or provider callbacks.
 */
@Component
@Slf4j
public class DatabaseQuietHoursPolicy {

    private final DatabaseQuietHoursProperties properties;
    private final Clock clock;
    private final Counter allowedCounter;
    private final Counter blockedCounter;
    private final AtomicInteger usedExecutions = new AtomicInteger();

    private LocalDate budgetWindowDate;

    @Autowired
    public DatabaseQuietHoursPolicy(DatabaseQuietHoursProperties properties,
                                    MeterRegistry meterRegistry) {
        this(properties, meterRegistry, Clock.systemUTC());
    }

    DatabaseQuietHoursPolicy(DatabaseQuietHoursProperties properties,
                             MeterRegistry meterRegistry,
                             Clock clock) {
        this.properties = properties;
        this.clock = clock;
        this.allowedCounter = Counter.builder("valueinsoft.database.quiet_hours.background_executions")
                .description("Application-owned background executions attempted during database quiet hours")
                .tag("outcome", "allowed")
                .register(meterRegistry);
        this.blockedCounter = Counter.builder("valueinsoft.database.quiet_hours.background_executions")
                .description("Application-owned background executions attempted during database quiet hours")
                .tag("outcome", "blocked")
                .register(meterRegistry);
        Gauge.builder("valueinsoft.database.quiet_hours.budget_used", usedExecutions, AtomicInteger::get)
                .description("Background execution budget consumed in the current database quiet-hours window")
                .register(meterRegistry);
    }

    public boolean isQuietNow() {
        return activeWindow(clock.instant()).active();
    }

    public synchronized boolean tryAcquireBackgroundExecution(String workload) {
        ActiveWindow window = activeWindow(clock.instant());
        if (!window.active()) {
            return true;
        }

        if (!window.startDate().equals(budgetWindowDate)) {
            budgetWindowDate = window.startDate();
            usedExecutions.set(0);
        }

        int maximum = properties.getMaximumBackgroundExecutionsPerWindow();
        if (usedExecutions.get() >= maximum) {
            blockedCounter.increment();
            log.debug("Background workload blocked by database quiet hours: {}", workload);
            return false;
        }

        usedExecutions.incrementAndGet();
        allowedCounter.increment();
        log.info("Background workload used database quiet-hours budget: {} ({}/{})",
                workload, usedExecutions.get(), maximum);
        return true;
    }

    public int usedExecutionsInCurrentWindow() {
        return usedExecutions.get();
    }

    private ActiveWindow activeWindow(Instant instant) {
        if (!properties.isEnabled()) {
            return ActiveWindow.inactive();
        }

        ZonedDateTime now = instant.atZone(properties.getTimezone());
        LocalTime current = now.toLocalTime();
        LocalTime start = properties.getStart();
        LocalTime end = properties.getEnd();

        if (start.isBefore(end)) {
            boolean active = !current.isBefore(start) && current.isBefore(end);
            return active ? new ActiveWindow(true, now.toLocalDate()) : ActiveWindow.inactive();
        }

        boolean active = !current.isBefore(start) || current.isBefore(end);
        if (!active) {
            return ActiveWindow.inactive();
        }
        LocalDate startDate = current.isBefore(end) ? now.toLocalDate().minusDays(1) : now.toLocalDate();
        return new ActiveWindow(true, startDate);
    }

    private record ActiveWindow(boolean active, LocalDate startDate) {
        private static ActiveWindow inactive() {
            return new ActiveWindow(false, null);
        }
    }
}
