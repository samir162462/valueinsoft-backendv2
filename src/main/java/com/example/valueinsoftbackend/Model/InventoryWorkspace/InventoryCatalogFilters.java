package com.example.valueinsoftbackend.Model.InventoryWorkspace;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.util.ArrayList;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class InventoryCatalogFilters {
    @Size(max = 10)
    private ArrayList<String> stockState = new ArrayList<>();
    @Size(max = 10)
    private ArrayList<String> itemState = new ArrayList<>();
    private String businessLineKey;
    private String templateKey;
    private Integer supplierId;
    private String major;
    private String groupKey;
    private String categoryKey;
    private String subcategoryKey;
    @PositiveOrZero
    private Integer quantityMin;
    @PositiveOrZero
    private Integer quantityMax;
    @PositiveOrZero
    private Integer buyPriceMin;
    @PositiveOrZero
    private Integer buyPriceMax;
    @PositiveOrZero
    private Integer sellPriceMin;
    @PositiveOrZero
    private Integer sellPriceMax;
    private Boolean hasBarcode;
    private Boolean hasSupplier;
    @PositiveOrZero
    private Integer lowStockThreshold;
    private Boolean excludeSerializedFromLowStock;
    private Boolean includeOutOfStockInLowStock;
    @Pattern(regexp = "^$|^\\d{4}-\\d{2}-\\d{2}$")
    private String createdFrom;
    @Pattern(regexp = "^$|^\\d{4}-\\d{2}-\\d{2}$")
    private String createdTo;
    @Pattern(regexp = "^$|^\\d{4}-\\d{2}-\\d{2}$")
    private String lastMovementFrom;
    @Pattern(regexp = "^$|^\\d{4}-\\d{2}-\\d{2}$")
    private String lastMovementTo;
}
