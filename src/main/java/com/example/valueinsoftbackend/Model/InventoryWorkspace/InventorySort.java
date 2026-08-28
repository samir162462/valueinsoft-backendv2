package com.example.valueinsoftbackend.Model.InventoryWorkspace;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class InventorySort {
    @NotBlank
    @Pattern(
            regexp = "updatedAt|productName|quantityOnHand|reservedQuantity|availableQuantity|incomingQuantity|forecastQuantity|reorderPoint|buyPrice|sellPrice|margin|categoryName|stockStatus|lastMovementAt|movementAt|quantityDelta|runningBalance",
            message = "field is not a supported inventory sort"
    )
    private String field;

    @NotBlank
    @Pattern(regexp = "(?i)asc|desc", message = "direction must be asc or desc")
    private String direction;
}
