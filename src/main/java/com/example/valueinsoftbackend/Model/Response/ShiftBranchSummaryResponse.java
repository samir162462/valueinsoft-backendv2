package com.example.valueinsoftbackend.Model.Response;

import java.math.BigDecimal;

public record ShiftBranchSummaryResponse(
        long totalCount,
        long openCount,
        long closedCount,
        BigDecimal netSales
) {
}
