package com.example.valueinsoftbackend.Model.Response;

import java.util.List;

public record OrderHeaderPageResponse(
        List<OrderHeaderResponse> items,
        Integer nextCursor,
        boolean hasMore,
        int pageSize
) {
}
