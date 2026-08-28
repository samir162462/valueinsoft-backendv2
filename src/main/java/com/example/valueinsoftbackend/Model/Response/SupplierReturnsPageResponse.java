package com.example.valueinsoftbackend.Model.Response;

import com.example.valueinsoftbackend.Model.SupplierBProduct;

import java.time.Instant;
import java.util.List;

public record SupplierReturnsPageResponse(
        List<SupplierBProduct> items,
        Instant nextBeforeTime,
        Integer nextBeforeId,
        boolean hasMore,
        int pageSize
) {
}
