package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Config.EndpointOwnership;
import com.example.valueinsoftbackend.Model.Billing.BillingInstaPayAdminModels.DecisionRequest;
import com.example.valueinsoftbackend.Model.Billing.BillingInstaPayAdminModels.DecisionResponse;
import com.example.valueinsoftbackend.Model.Billing.BillingInstaPayAdminModels.ProofUrlResponse;
import com.example.valueinsoftbackend.Model.Billing.BillingInstaPayAdminModels.ReviewPageResponse;
import com.example.valueinsoftbackend.Service.billing.BillingInstaPayReconciliationService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;

@RestController
@RequestMapping("/api/platform-admin/billing/instapay-receipts")
public class PlatformAdminInstaPayController {

    private final BillingInstaPayReconciliationService reconciliationService;

    public PlatformAdminInstaPayController(BillingInstaPayReconciliationService reconciliationService) {
        this.reconciliationService = reconciliationService;
    }

    @GetMapping
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.ADMIN_UI,
            owner = "web-admin-commercial-instapay-review",
            capability = "platform.billing.read",
            dataScope = EndpointOwnership.DataScope.PLATFORM
    )
    public ReviewPageResponse findReceipts(Principal principal,
                                           @RequestParam(required = false) String status,
                                           @RequestParam(required = false) Integer tenantId,
                                           @RequestParam(defaultValue = "1") int page,
                                           @RequestParam(defaultValue = "20") int size) {
        return reconciliationService.findForAuthenticatedUser(
                principal.getName(), status, tenantId, page, size);
    }

    @GetMapping("/{receiptId}/proof-url")
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.ADMIN_UI,
            owner = "web-admin-commercial-instapay-review",
            capability = "platform.billing.read",
            dataScope = EndpointOwnership.DataScope.PLATFORM
    )
    public ProofUrlResponse getProofUrl(Principal principal, @PathVariable long receiptId) {
        return reconciliationService.proofUrlForAuthenticatedUser(principal.getName(), receiptId);
    }

    @PostMapping("/{receiptId}/decision")
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.ADMIN_UI,
            owner = "web-admin-commercial-instapay-review",
            capability = "platform.admin.write",
            dataScope = EndpointOwnership.DataScope.PLATFORM
    )
    public DecisionResponse decide(Principal principal,
                                   @PathVariable long receiptId,
                                   @RequestBody DecisionRequest request) {
        return reconciliationService.decideForAuthenticatedUser(principal.getName(), receiptId, request);
    }
}
