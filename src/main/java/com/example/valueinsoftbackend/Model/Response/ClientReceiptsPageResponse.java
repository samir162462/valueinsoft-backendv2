package com.example.valueinsoftbackend.Model.Response;

import com.example.valueinsoftbackend.Model.Sales.ClientReceipt;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record ClientReceiptsPageResponse(
        List<ClientReceipt> items,
        Instant nextBeforeTime,
        Integer nextBeforeId,
        boolean hasMore,
        int pageSize,
        long totalCount,
        BigDecimal totalAmount
) {
}
