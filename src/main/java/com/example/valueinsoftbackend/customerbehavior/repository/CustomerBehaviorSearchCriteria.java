package com.example.valueinsoftbackend.customerbehavior.repository;

import com.example.valueinsoftbackend.customerbehavior.dto.CustomerBehaviorConfig;
import com.example.valueinsoftbackend.customerbehavior.dto.CustomerSegment;

public record CustomerBehaviorSearchCriteria(
        CustomerSegment segment,
        int minimumOrders,
        String search,
        int page,
        int pageSize,
        Sort sort,
        boolean ascending,
        CustomerBehaviorConfig config
) {
    public enum Sort {
        TOTAL_SPEND,
        CUSTOMER_NAME,
        BRANCH_NAME,
        SEGMENT,
        LAST_PURCHASE,
        DAYS_INACTIVE,
        ORDERS,
        AVERAGE_ORDER_VALUE,
        FAVORITE_CATEGORY,
        DISCOUNT_RATIO,
        RETURN_RATIO
    }
}
