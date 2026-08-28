package com.example.valueinsoftbackend.Model.Request.InventoryWorkspace;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;



@Data
@NoArgsConstructor
@AllArgsConstructor
public class InventoryQuickFindRequest {
    @NotNull
    private Integer branchId;

    @NotNull
    private Integer companyId;

    @NotBlank
    private String query;

    private String exactType = "auto";
    @Min(1)
    @Max(100)
    private Integer limit = 10;
}
