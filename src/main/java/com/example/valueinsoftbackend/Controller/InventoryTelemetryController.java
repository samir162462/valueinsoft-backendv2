package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Config.EndpointOwnership;
import com.example.valueinsoftbackend.Model.Request.Inventory.InventoryClientTelemetryRequest;
import com.example.valueinsoftbackend.Service.inventory.InventoryObservabilityMetrics;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;

@RestController
@Validated
@RequestMapping({"/api/inventory/telemetry", "/api/v2/inventory/telemetry"})
public class InventoryTelemetryController {

    private final InventoryObservabilityMetrics metrics;
    private final AuthorizationService authorizationService;

    public InventoryTelemetryController(InventoryObservabilityMetrics metrics,
                                        AuthorizationService authorizationService) {
        this.metrics = metrics;
        this.authorizationService = authorizationService;
    }

    @PostMapping("/events")
    @EndpointOwnership(consumer = EndpointOwnership.Consumer.BRANCH_UI, owner = "inventory-observability", capability = "inventory.item.read", dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH)
    public ResponseEntity<Void> record(@Valid @RequestBody InventoryClientTelemetryRequest request,
                                       Principal principal) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                request.companyId(),
                request.branchId(),
                "inventory.item.read"
        );
        metrics.recordClientEvent(request);
        return ResponseEntity.accepted().build();
    }
}
