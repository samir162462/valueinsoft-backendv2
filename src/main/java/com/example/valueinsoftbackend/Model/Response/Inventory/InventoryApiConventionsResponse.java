package com.example.valueinsoftbackend.Model.Response.Inventory;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

@Schema(description = "Machine-readable conventions shared by Inventory API v2 endpoints")
public record InventoryApiConventionsResponse(
        String version,
        String basePath,
        PaginationConvention pagination,
        FilteringConvention filtering,
        SortingConvention sorting,
        ErrorConvention errors,
        ConcurrencyConvention concurrency,
        IdempotencyConvention idempotency
) {
    public record PaginationConvention(
            String requestPageField,
            String requestPageSizeField,
            int firstPage,
            int defaultPageSize,
            int maximumPageSize,
            List<String> responseFields
    ) {
    }

    public record FilteringConvention(
            String transport,
            String field,
            String combination,
            String unknownFieldBehavior
    ) {
    }

    public record SortingConvention(
            String field,
            List<String> directions,
            String invalidSortBehavior
    ) {
    }

    public record ErrorConvention(
            String schema,
            List<String> fields,
            Map<Integer, String> standardCodes
    ) {
    }

    public record ConcurrencyConvention(
            String requestField,
            int conflictStatus,
            String conflictCode
    ) {
    }

    public record IdempotencyConvention(
            String requestField,
            int createdStatus,
            int replayStatus,
            int payloadConflictStatus,
            String payloadConflictCode
    ) {
    }
}
