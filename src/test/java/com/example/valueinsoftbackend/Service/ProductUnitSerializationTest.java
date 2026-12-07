package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.Model.Inventory.ProductUnit;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProductUnitSerializationTest {
    @Test
    void publishesStoredConditionValuesAsAnObject() throws Exception {
        ProductUnit unit = new ProductUnit();
        var stored = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
        stored.put("batteryHealthPercent", 94);
        stored.put("screenCondition", "Good");
        unit.setAttributeOverrides(stored);
        JsonMapper responseMapper = JsonMapper.builder().build();
        var response = responseMapper.readTree(responseMapper.writeValueAsString(unit));
        assertEquals(94, response.path("attributeOverrides").path("batteryHealthPercent").asInt());
        assertEquals("Good", response.path("attributeOverrides").path("screenCondition").asText());
    }
}
