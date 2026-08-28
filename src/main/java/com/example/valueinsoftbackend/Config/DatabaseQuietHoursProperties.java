package com.example.valueinsoftbackend.Config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

import java.time.LocalTime;
import java.time.ZoneId;

/**
 * Cost-control policy for application-owned background work. User/API traffic
 * is deliberately not blocked: an interactive request may wake PostgreSQL.
 */
@Component
@ConfigurationProperties(prefix = "vls.database.quiet-hours")
@Validated
@Getter
@Setter
public class DatabaseQuietHoursProperties {

    private boolean enabled = false;

    @NotNull
    private ZoneId timezone = ZoneId.of("Africa/Cairo");

    @NotNull
    private LocalTime start = LocalTime.MIDNIGHT;

    @NotNull
    private LocalTime end = LocalTime.of(6, 0);

    /**
     * Hard ceiling for application-owned background executions in one quiet
     * window. Production defaults to zero; values above ten are rejected.
     */
    @Min(0)
    @Max(10)
    private int maximumBackgroundExecutionsPerWindow = 0;

    @AssertTrue(message = "vls.database.quiet-hours start and end must define a non-zero window")
    public boolean isWindowValid() {
        return start != null && end != null && !start.equals(end);
    }
}
