package com.example.valueinsoftbackend.Service.operations;

import com.example.valueinsoftbackend.Config.DatabaseQuietHoursProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

class DatabaseQuietHoursPolicyTest {

    @Test
    void blocksAllBackgroundExecutionsWhenQuietWindowBudgetIsZero() {
        DatabaseQuietHoursPolicy policy = policyAt("2026-08-10T01:00:00Z", 0);

        assertThat(policy.isQuietNow()).isTrue();
        assertThat(policy.tryAcquireBackgroundExecution("periodic-job")).isFalse();
        assertThat(policy.usedExecutionsInCurrentWindow()).isZero();
    }

    @Test
    void permitsOnlyTheConfiguredNumberOfExceptionalExecutions() {
        DatabaseQuietHoursPolicy policy = policyAt("2026-08-10T01:00:00Z", 1);

        assertThat(policy.tryAcquireBackgroundExecution("necessary-job")).isTrue();
        assertThat(policy.tryAcquireBackgroundExecution("second-job")).isFalse();
        assertThat(policy.usedExecutionsInCurrentWindow()).isEqualTo(1);
    }

    @Test
    void doesNotRestrictBackgroundWorkOutsideQuietHours() {
        DatabaseQuietHoursPolicy policy = policyAt("2026-08-10T10:00:00Z", 0);

        assertThat(policy.isQuietNow()).isFalse();
        assertThat(policy.tryAcquireBackgroundExecution("daytime-job")).isTrue();
    }

    private DatabaseQuietHoursPolicy policyAt(String instant, int budget) {
        DatabaseQuietHoursProperties properties = new DatabaseQuietHoursProperties();
        properties.setEnabled(true);
        properties.setTimezone(ZoneId.of("UTC"));
        properties.setStart(LocalTime.MIDNIGHT);
        properties.setEnd(LocalTime.of(6, 0));
        properties.setMaximumBackgroundExecutionsPerWindow(budget);
        return new DatabaseQuietHoursPolicy(
                properties,
                new SimpleMeterRegistry(),
                Clock.fixed(Instant.parse(instant), ZoneId.of("UTC")));
    }
}
