package com.example.valueinsoftbackend.Model.Response;

import com.example.valueinsoftbackend.Model.InventoryTransaction;

import java.time.Instant;
import java.util.List;

public record SupplierSalesPageResponse(
        List<InventoryTransaction> items,
        Instant nextBeforeTime,
        Integer nextBeforeId,
        boolean hasMore,
        int pageSize
) {
}
