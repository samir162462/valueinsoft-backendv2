package com.example.valueinsoftbackend.customerbehavior.repository;

import java.util.List;

public record CustomerBehaviorMetricPage(
        List<CustomerBehaviorMetricRecord> items,
        long total,
        int page,
        int pageSize,
        int totalPages
) {
}
