package com.example.valueinsoftbackend.Service;

import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PilotAccessTest {
    @Test void isolatedAndTimeBound() {
        var env = Map.of("RAILWAY_PROJECT_ID","4ce22a02-55c3-4485-810e-f39fc757d450",
                "RAILWAY_ENVIRONMENT_ID","892841a9-e92f-4d92-9650-491dce348e76");
        var start = LocalDate.of(2026,12,6);
        assertTrue(SubscriptionService.pilotAccess(env,1,1,start));
        assertFalse(SubscriptionService.pilotAccess(Map.of(),1,1,start));
        assertFalse(SubscriptionService.pilotAccess(env,2,1,start));
        assertFalse(SubscriptionService.pilotAccess(env,1,2,start));
        assertFalse(SubscriptionService.pilotAccess(env,1,1,start.minusDays(1)));
        assertFalse(SubscriptionService.pilotAccess(env,1,1,start.plusDays(15)));
    }
}
