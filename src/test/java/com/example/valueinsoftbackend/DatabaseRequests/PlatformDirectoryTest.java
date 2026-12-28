package com.example.valueinsoftbackend.DatabaseRequests;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.example.valueinsoftbackend.DatabaseRequests.DbPlatformAdminReadModels.*;

class PlatformDirectoryTest {
    @Test void ordersOnlyByKnownColumns() {
        assertEquals("created_at DESC", directoryOrder(null));
        assertEquals("created_at DESC", directoryOrder("unknown"));
        assertEquals("company_name ASC", directoryOrder("name"));
        assertEquals("unpaid_branch_subscriptions DESC", directoryOrder("-unpaid"));
    }

    @Test void scopesOnlyUseKnownPredicates() {
        assertEquals("", directoryScope(null));
        assertEquals("", directoryScope("other"));
        for (String scope : new String[]{"locked", "unpaid", "branches", "subscribed"}) {
            assertTrue(directoryScope(scope).startsWith(" AND "));
        }
    }
}
