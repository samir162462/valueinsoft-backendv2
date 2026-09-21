package com.example.valueinsoftbackend.Controller.MainAppController;

/*
 * Copyright (c) Samir Filifl
 */


import lombok.extern.slf4j.Slf4j;

import com.example.valueinsoftbackend.Config.BillingProperties;
import com.example.valueinsoftbackend.Config.EndpointOwnership;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Branch;
import com.example.valueinsoftbackend.Model.Billing.BillingAccountBalanceResponse;
import com.example.valueinsoftbackend.Model.Billing.BillingBalanceTopUpRequest;
import com.example.valueinsoftbackend.Model.Billing.BillingBalanceTopUpResponse;
import com.example.valueinsoftbackend.Model.Billing.BillingPaymentInitiationRequest;
import com.example.valueinsoftbackend.Model.Billing.BillingPaymentInitiationResponse;
import com.example.valueinsoftbackend.Model.Request.CreateSubscriptionRequest;
import com.example.valueinsoftbackend.Service.billing.BillingBalanceTopUpService;
import com.example.valueinsoftbackend.Service.billing.BillingBalanceService;
import com.example.valueinsoftbackend.Service.billing.BillingPaymentInitiationCheckoutHydrator;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.Service.branch.BranchService;
import com.example.valueinsoftbackend.Service.SubscriptionService;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.security.Principal;
import java.util.Map;

@RestController
@Validated
@RequestMapping("/appSubscription")
@Slf4j
public class AppSubscriptionController {

    private final SubscriptionService subscriptionService;
    private final BranchService branchService;
    private final AuthorizationService authorizationService;
    private final BillingProperties billingProperties;
    private final BillingPaymentInitiationCheckoutHydrator checkoutHydrator;
    private final BillingBalanceTopUpService billingBalanceTopUpService;
    private final BillingBalanceService billingBalanceService;

    public AppSubscriptionController(SubscriptionService subscriptionService,
                                     BranchService branchService,
                                     AuthorizationService authorizationService,
                                     BillingProperties billingProperties,
                                     BillingPaymentInitiationCheckoutHydrator checkoutHydrator,
                                     BillingBalanceTopUpService billingBalanceTopUpService,
                                     BillingBalanceService billingBalanceService) {
        this.subscriptionService = subscriptionService;
        this.branchService = branchService;
        this.authorizationService = authorizationService;
        this.billingProperties = billingProperties;
        this.checkoutHydrator = checkoutHydrator;
        this.billingBalanceTopUpService = billingBalanceTopUpService;
        this.billingBalanceService = billingBalanceService;
    }

    @GetMapping("/{branchId}/balance")
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.COMPANY_UI,
            owner = "company-subscription-settings",
            capability = "company.settings.read",
            dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH
    )
    public BillingAccountBalanceResponse getBranchCompanyBalance(@PathVariable @Positive int branchId,
                                                                 Principal principal) {
        assertBalanceFirstApisEnabled();
        Branch branch = branchService.getBranchById(branchId);
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                branch.getBranchOfCompanyId(),
                branchId,
                "company.settings.read"
        );
        return billingBalanceService.getBalance(branch.getBranchOfCompanyId(), null);
    }

    @RequestMapping(value = "/{branchId}", method = RequestMethod.GET)
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.COMPANY_UI,
            owner = "company-subscription-settings",
            capability = "company.settings.read",
            dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH
    )
    public Object appModelSubscriptionByBranchId(@PathVariable @Positive int branchId,
                                                 Principal principal) {
        Branch branch = branchService.getBranchById(branchId);
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                branch.getBranchOfCompanyId(),
                branchId,
                "company.settings.read"
        );
        return subscriptionService.getBranchSubscription(branchId);
    }

    @RequestMapping(value = "/AddSubscription", method = RequestMethod.POST)
    @Deprecated(forRemoval = true)
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.COMPANY_UI,
            owner = "company-subscription-settings",
            capability = "company.settings.edit",
            dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH,
            lifecycle = EndpointOwnership.Lifecycle.DEPRECATED
    )
    public String addSubscription(@Valid @RequestBody CreateSubscriptionRequest appModelSubscription,
                                  Principal principal) {
        Branch branch = branchService.getBranchById(appModelSubscription.getBranchId());
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                branch.getBranchOfCompanyId(),
                appModelSubscription.getBranchId(),
                "company.settings.edit"
        );
        return subscriptionService.addBranchSubscription(appModelSubscription, principal.getName());
    }

    @PostMapping("/{branchId}/initiate-payment")
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.COMPANY_UI,
            owner = "company-subscription-settings",
            capability = "company.settings.edit",
            dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH
    )
    public ResponseEntity<BillingPaymentInitiationResponse> initiateBranchPayment(
            @PathVariable @Positive int branchId,
            @RequestBody(required = false) BillingPaymentInitiationRequest request,
            Principal principal) {
        assertBalanceFirstApisEnabled();
        Branch branch = branchService.getBranchById(branchId);
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                branch.getBranchOfCompanyId(),
                branchId,
                "company.settings.edit"
        );
        BillingPaymentInitiationResponse response =
                checkoutHydrator.hydrateCheckoutUrl(subscriptionService.initiateBranchPayment(branchId, request, principal.getName()));
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/{branchId}/topup")
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.COMPANY_UI,
            owner = "company-subscription-operations",
            capability = "company.settings.edit",
            dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH
    )
    public ResponseEntity<BillingBalanceTopUpResponse> initiateBalanceTopUp(
            @PathVariable @Positive int branchId,
            @Valid @RequestBody BillingBalanceTopUpRequest request,
            Principal principal) {
        assertBalanceFirstApisEnabled();
        Branch branch = branchService.getBranchById(branchId);
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                branch.getBranchOfCompanyId(),
                branchId,
                "company.settings.edit"
        );
        BillingBalanceTopUpResponse response = billingBalanceTopUpService.initiateTopUp(
                branch.getBranchOfCompanyId(),
                branchId,
                request,
                principal.getName()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    private void assertBalanceFirstApisEnabled() {
        if (!billingProperties.isBalanceFirstPaymentApisEnabled()) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "BILLING_BALANCE_FIRST_APIS_DISABLED",
                    "Balance-first billing payment APIs are disabled by rollout configuration"
            );
        }
    }

    @GetMapping(path = {"/Res"})
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.PUBLIC,
            owner = "paymob-browser-redirect",
            dataScope = EndpointOwnership.DataScope.PUBLIC
    )
    public Map<String, String> payMobTransactionCallBack(@RequestParam(required = false) Map<String, String> qparams) {
        log.debug("Received PayMob redirect callback query params: {}", qparams.keySet());
        return qparams;
    }
}
