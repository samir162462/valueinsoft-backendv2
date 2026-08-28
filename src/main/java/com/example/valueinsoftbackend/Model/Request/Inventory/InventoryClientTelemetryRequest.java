package com.example.valueinsoftbackend.Model.Request.Inventory;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

public record InventoryClientTelemetryRequest(
        @NotNull @Positive Integer companyId,
        @NotNull @Positive Integer branchId,
        @NotNull Event event,
        @NotNull Outcome outcome,
        @PositiveOrZero @Max(86_400_000) Long durationMs,
        @PositiveOrZero @Max(1_000_000) Long itemCount
) {
    public enum Event {
        WORKSPACE_VIEW,
        SEARCH_COMPLETED,
        RECEIPT_COMPLETED,
        TRANSFER_COMPLETED,
        IMPORT_VALIDATED,
        IMPORT_COMPLETED,
        ADJUSTMENT_COMPLETED,
        DAMAGE_COMPLETED,
        SUPPLIER_RETURN_COMPLETED
    }

    public enum Outcome {
        SUCCESS,
        PARTIAL,
        FAILURE,
        CANCELLED
    }
}
