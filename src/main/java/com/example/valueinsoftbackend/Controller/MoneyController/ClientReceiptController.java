/*
 * Copyright (c) Samir Filifl
 */

package com.example.valueinsoftbackend.Controller.MoneyController;

import com.example.valueinsoftbackend.Model.Request.CreateClientReceiptRequest;
import com.example.valueinsoftbackend.Model.Sales.ClientReceipt;
import com.example.valueinsoftbackend.Model.Response.ClientReceiptsPageResponse;
import com.example.valueinsoftbackend.Config.EndpointOwnership;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.Service.client.ClientReceiptService;
import com.example.valueinsoftbackend.notification.producer.NotificationPilotIntegrationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.security.Principal;
import java.util.ArrayList;
import java.time.Instant;

@RestController
@Validated
@RequestMapping("/CR")
public class ClientReceiptController {

    private final ClientReceiptService clientReceiptService;
    private final AuthorizationService authorizationService;
    private NotificationPilotIntegrationService notificationPilotIntegrationService;

    public ClientReceiptController(ClientReceiptService clientReceiptService,
                                   AuthorizationService authorizationService) {
        this.clientReceiptService = clientReceiptService;
        this.authorizationService = authorizationService;
    }

    @Autowired(required = false)
    void setNotificationPilotIntegrationService(
            NotificationPilotIntegrationService notificationPilotIntegrationService) {
        this.notificationPilotIntegrationService = notificationPilotIntegrationService;
    }

    @GetMapping("/{companyId}/{clientId}")
    @Deprecated(forRemoval = true)
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.COMPANY_UI,
            owner = "legacy-client-finance-history",
            capability = "finance.entry.read",
            dataScope = EndpointOwnership.DataScope.COMPANY,
            lifecycle = EndpointOwnership.Lifecycle.DEPRECATED
    )
    public ResponseEntity<Object> clientReceipts(
            @PathVariable @Positive int companyId,
            @PathVariable @Positive int clientId,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                null,
                "finance.entry.read"
        );
        String successor = "/CR/v2/" + companyId + "/clients/" + clientId + "?size=200";
        return deprecatedResponse(successor, clientReceiptService.getClientReceipts(companyId, clientId));
    }

    @GetMapping("/{companyId}/{branchId}/{startTime}/{endTime}")
    @Deprecated(forRemoval = true)
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.BRANCH_UI,
            owner = "legacy-branch-finance-history",
            capability = "finance.entry.read",
            dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH,
            lifecycle = EndpointOwnership.Lifecycle.DEPRECATED
    )
    public ResponseEntity<Object> clientReceiptsByTime(
            @PathVariable @Positive int companyId,
            @PathVariable @Positive int branchId,
            @PathVariable String startTime,
            @PathVariable String endTime,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                branchId,
                "finance.entry.read"
        );
        String successor = "/CR/v2/" + companyId + "/branches/" + branchId
                + "?startTime=" + startTime + "&endTime=" + endTime + "&size=200";
        return deprecatedResponse(successor,
                clientReceiptService.getClientReceiptsByTime(companyId, branchId, startTime, endTime));
    }

    @GetMapping("/v2/{companyId}/clients/{clientId}")
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.COMPANY_UI,
            owner = "client-finance-history",
            capability = "finance.entry.read",
            dataScope = EndpointOwnership.DataScope.COMPANY
    )
    public ClientReceiptsPageResponse clientReceiptsPage(
            @PathVariable @Positive int companyId,
            @PathVariable @Positive int clientId,
            @RequestParam(required = false) @Positive Integer branchId,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant beforeTime,
            @RequestParam(required = false) @Positive Integer beforeId,
            @RequestParam(required = false) @Positive Integer size,
            Principal principal) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(), companyId, branchId, "finance.entry.read");
        return clientReceiptService.getClientReceiptsPage(
                companyId, clientId, branchId, beforeTime, beforeId, size);
    }

    @GetMapping("/v2/{companyId}/branches/{branchId}")
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.BRANCH_UI,
            owner = "branch-finance-history",
            capability = "finance.entry.read",
            dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH
    )
    public ClientReceiptsPageResponse branchReceiptsPage(
            @PathVariable @Positive int companyId,
            @PathVariable @Positive int branchId,
            @RequestParam String startTime,
            @RequestParam String endTime,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant beforeTime,
            @RequestParam(required = false) @Positive Integer beforeId,
            @RequestParam(required = false) @Positive Integer size,
            Principal principal) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(), companyId, branchId, "finance.entry.read");
        return clientReceiptService.getBranchReceiptsPage(
                companyId, branchId, startTime, endTime, beforeTime, beforeId, size);
    }

    @PostMapping("/{companyId}")
    public ClientReceipt addClientReceipts(
            @Valid @RequestBody CreateClientReceiptRequest clientReceipt,
            @PathVariable @Positive int companyId,
            Principal principal
    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                clientReceipt.getBranchId(),
                "finance.entry.create"
        );
        ClientReceipt created = clientReceiptService.addClientReceipt(companyId, clientReceipt);
        if (notificationPilotIntegrationService != null) {
            notificationPilotIntegrationService.afterFinancePaymentReceived(
                    companyId,
                    created.getBranchId(),
                    created.getCrId(),
                    "client_receipt",
                    created.getAmount(),
                    clientReceipt.getCurrencyCode(),
                    principal.getName());
        }
        return created;
    }

    private ResponseEntity<Object> deprecatedResponse(String successor, Object body) {
        return ResponseEntity.ok()
                .header("Deprecation", "true")
                .header("Sunset", "Wed, 30 Sep 2026 23:59:59 GMT")
                .header("Link", "<" + successor + ">; rel=\"successor-version\"")
                .body(body);
    }
}
