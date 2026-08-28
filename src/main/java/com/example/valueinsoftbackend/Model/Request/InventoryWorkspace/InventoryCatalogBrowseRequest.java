package com.example.valueinsoftbackend.Model.Request.InventoryWorkspace;

import com.example.valueinsoftbackend.Model.InventoryWorkspace.InventoryCatalogFilters;
import com.example.valueinsoftbackend.Model.InventoryWorkspace.InventorySort;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;


import java.util.ArrayList;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class InventoryCatalogBrowseRequest {
    @NotNull
    private Integer branchId;

    @NotNull
    private Integer companyId;

    private String query;
    @Min(1)
    private Integer page = 1;

    @Min(1)
    @Max(200)
    private Integer pageSize = 25;

    @Valid
    private InventorySort sort = new InventorySort("updatedAt", "desc");

    private ArrayList<String> chips = new ArrayList<>();

    @Valid
    private InventoryCatalogFilters filters = new InventoryCatalogFilters();
}
