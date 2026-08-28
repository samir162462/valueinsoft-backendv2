package com.example.valueinsoftbackend.Controller;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.security.Principal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class PlatformAdminControllerDetailValidationTest {

    @Test
    void clientAndProductDetailLimitsArePositiveAndAtMostOneThousand() throws Exception {
        assertValidatedLimit("getCompanyClients");
        assertValidatedLimit("getCompanyProducts");
    }

    private void assertValidatedLimit(String methodName) throws Exception {
        Method method = PlatformAdminController.class.getMethod(
                methodName, Principal.class, int.class, Integer.class, Integer.class);
        Positive tenantPositive = method.getParameters()[1].getAnnotation(Positive.class);
        Positive branchPositive = method.getParameters()[2].getAnnotation(Positive.class);
        Positive maxPositive = method.getParameters()[3].getAnnotation(Positive.class);
        Max max = method.getParameters()[3].getAnnotation(Max.class);

        assertNotNull(tenantPositive);
        assertNotNull(branchPositive);
        assertNotNull(maxPositive);
        assertNotNull(max);
        assertEquals(1000, max.value());
    }
}
