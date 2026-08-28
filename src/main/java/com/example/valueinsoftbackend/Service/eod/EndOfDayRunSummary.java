package com.example.valueinsoftbackend.Service.eod;

import java.time.LocalDate;

public record EndOfDayRunSummary(
        LocalDate businessDate,
        boolean executed,
        int totalChecks,
        int successfulChecks,
        int failedChecks
) {
    public static EndOfDayRunSummary lockNotAcquired(LocalDate businessDate, int totalChecks) {
        return new EndOfDayRunSummary(businessDate, false, totalChecks, 0, 0);
    }
}
