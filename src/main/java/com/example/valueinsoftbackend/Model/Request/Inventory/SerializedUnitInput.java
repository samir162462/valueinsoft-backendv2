package com.example.valueinsoftbackend.Model.Request.Inventory;

import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.HashMap;
import java.util.Map;

@Data
@NoArgsConstructor
public class SerializedUnitInput {
    @Size(max = 100)
    private String unitIdentifier;

    @Size(max = 32)
    private String imei;

    @Size(max = 15)
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String imei2;

    @Size(max = 100)
    private String serialNumber;

    @Size(max = 30)
    private String conditionCode;

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private Integer batteryHealthPercent;

    @Size(max = 80)
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String screenCondition;

    @Size(max = 80)
    private String templateKeyOverride;

    private Map<String, Object> attributeOverrides = new HashMap<>();

    public SerializedUnitInput(String unitIdentifier, String imei, String serialNumber, String conditionCode) {
        this.unitIdentifier = unitIdentifier;
        this.imei = imei;
        this.serialNumber = serialNumber;
        this.conditionCode = conditionCode;
    }
}
