package com.example.valueinsoftbackend.Model.Request.InventoryCatalog;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class InventoryCatalogLifecycleRequest {
    @NotNull
    @Positive
    private Integer companyId;

    @NotNull
    @Positive
    private Integer branchId;

    @NotNull
    @Positive
    private Long expectedVersion;

    @NotNull
    private String status;

    @Size(max = 500)
    private String reason;

    private Boolean forceWithStock = false;
}
