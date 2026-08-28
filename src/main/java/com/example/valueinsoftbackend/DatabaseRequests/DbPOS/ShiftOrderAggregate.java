package com.example.valueinsoftbackend.DatabaseRequests.DbPOS;

import java.math.BigDecimal;

public record ShiftOrderAggregate(
        int orderCount,
        BigDecimal grossSales,
        BigDecimal netSales,
        BigDecimal discountTotal,
        BigDecimal refundTotal
) {
}
