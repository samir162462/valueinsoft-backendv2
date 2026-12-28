package com.example.valueinsoftbackend;

import com.example.valueinsoftbackend.Model.InventoryDraft.InventoryDraftModels;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class InventoryDraftPayloadTest {
    @Test
    void httpReaderKeepsNestedDraftDataForCreateAndUpdate() {
        var mapper = JsonMapper.builder().build();
        var create = mapper.readValue("""
                {"companyId":1,"branchId":2,"draftKind":"CATALOG_PRODUCT","idempotencyKey":"one",
                 "payload":{"catalogRequest":{"nameEn":"Cable","prices":[99.5,100]}}}
                """, InventoryDraftModels.CreateRequest.class);
        var update = mapper.readValue("""
                {"expectedVersion":0,"idempotencyKey":"two","payload":{"catalogRequest":{"nameEn":"Phone"}}}
                """, InventoryDraftModels.UpdateRequest.class);
        assertEquals(99.5, create.payload().at("/catalogRequest/prices/0").doubleValue());
        assertEquals("Phone", update.payload().at("/catalogRequest/nameEn").textValue());
    }
}
