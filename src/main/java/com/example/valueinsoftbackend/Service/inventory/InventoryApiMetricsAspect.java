package com.example.valueinsoftbackend.Service.inventory;

import io.micrometer.core.instrument.Timer;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

@Aspect
@Component
public class InventoryApiMetricsAspect {

    private final InventoryObservabilityMetrics metrics;

    public InventoryApiMetricsAspect(InventoryObservabilityMetrics metrics) {
        this.metrics = metrics;
    }

    @Around(
            "execution(public * com.example.valueinsoftbackend.Controller.Inventory*Controller.*(..))"
                    + " || execution(public * com.example.valueinsoftbackend.Controller.posController.InventoryTransactionController.*(..))"
    )
    public Object observeInventoryApi(ProceedingJoinPoint joinPoint) throws Throwable {
        Timer.Sample sample = metrics.startApiRequest();
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        String controller = signature.getDeclaringType().getSimpleName();
        String operation = signature.getName();
        String outcome = "success";

        try {
            Object result = joinPoint.proceed();
            if (result instanceof ResponseEntity<?> response && response.getStatusCode().isError()) {
                outcome = "error";
            }
            return result;
        } catch (Throwable throwable) {
            outcome = "error";
            throw throwable;
        } finally {
            metrics.finishApiRequest(sample, controller, operation, outcome);
        }
    }
}
