package com.example.valueinsoftbackend.Model.Request.Inventory;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

@Data
public class SerializedUnitTemplateOverrideRequest {
    @Size(max = 80)
    private String templateKeyOverride;

    private Map<String, Object> attributeOverrides = new LinkedHashMap<>();

    @NotNull
    @PositiveOrZero
    private Long expectedVersion;
}
