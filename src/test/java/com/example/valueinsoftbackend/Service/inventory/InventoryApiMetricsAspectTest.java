package com.example.valueinsoftbackend.Service.inventory;

import com.example.valueinsoftbackend.Controller.InventoryWorkspaceController;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class InventoryApiMetricsAspectTest {

    @Test
    void recordsSuccessfulInventoryApiCall() throws Throwable {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        InventoryApiMetricsAspect aspect = new InventoryApiMetricsAspect(
                new InventoryObservabilityMetrics(registry)
        );
        ProceedingJoinPoint joinPoint = joinPoint("browseCatalog");
        when(joinPoint.proceed()).thenReturn("ok");

        Object result = aspect.observeInventoryApi(joinPoint);

        assertEquals("ok", result);
        assertEquals(1.0, registry.get("valueinsoft.inventory.api.requests")
                .tags(
                        "controller", "InventoryWorkspaceController",
                        "operation", "browseCatalog",
                        "outcome", "success"
                )
                .counter()
                .count());
    }

    @Test
    void recordsFailedInventoryApiCallAndRethrows() throws Throwable {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        InventoryApiMetricsAspect aspect = new InventoryApiMetricsAspect(
                new InventoryObservabilityMetrics(registry)
        );
        ProceedingJoinPoint joinPoint = joinPoint("browseCatalog");
        when(joinPoint.proceed()).thenThrow(new IllegalStateException("failed"));

        assertThrows(IllegalStateException.class, () -> aspect.observeInventoryApi(joinPoint));
        assertEquals(1.0, registry.get("valueinsoft.inventory.api.requests")
                .tags(
                        "controller", "InventoryWorkspaceController",
                        "operation", "browseCatalog",
                        "outcome", "error"
                )
                .counter()
                .count());
    }

    private ProceedingJoinPoint joinPoint(String methodName) {
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(signature.getDeclaringType()).thenReturn(InventoryWorkspaceController.class);
        when(signature.getName()).thenReturn(methodName);
        return joinPoint;
    }
}
