package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Config.EndpointOwnership;
import com.example.valueinsoftbackend.Model.Branch;
import com.example.valueinsoftbackend.Model.BranchSettings.BranchSettingsBundleResponse;
import com.example.valueinsoftbackend.Model.Company;
import com.example.valueinsoftbackend.Model.Request.BranchSettings.BranchSettingsBatchUpdateRequest;
import com.example.valueinsoftbackend.Model.Request.CreateBranchRequest;
import com.example.valueinsoftbackend.Model.Request.BranchOnboardingStepUpdateRequest;
import com.example.valueinsoftbackend.Model.Response.BranchCreationResponse;
import com.example.valueinsoftbackend.Model.Response.BranchOnboardingResponse;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.Service.branch.BranchService;
import com.example.valueinsoftbackend.Service.branch.BranchSettingsService;
import com.example.valueinsoftbackend.Service.branch.BranchOnboardingService;
import com.example.valueinsoftbackend.Service.company.CompanyService;
import com.example.valueinsoftbackend.Service.SubscriptionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.security.Principal;
import java.util.ArrayList;
import java.util.Map;

@RestController
@Validated
@RequestMapping("/Branch")
public class BranchController {

    private final CompanyService companyService;
    private final BranchService branchService;
    private final SubscriptionService subscriptionService;
    private final AuthorizationService authorizationService;
    private final BranchSettingsService branchSettingsService;
    private final BranchOnboardingService branchOnboardingService;

    @Autowired
    public BranchController(CompanyService companyService,
                            BranchService branchService,
                            SubscriptionService subscriptionService,
                            AuthorizationService authorizationService,
                            BranchSettingsService branchSettingsService,
                            BranchOnboardingService branchOnboardingService) {
        this.companyService = companyService;
        this.branchService = branchService;
        this.subscriptionService = subscriptionService;
        this.authorizationService = authorizationService;
        this.branchSettingsService = branchSettingsService;
        this.branchOnboardingService = branchOnboardingService;
    }

    @RequestMapping(value = "/getBranchById", method = RequestMethod.GET)
    @Deprecated(forRemoval = true)
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.INTERNAL,
            owner = "legacy-company-settings-compatibility",
            capability = "company.settings.read",
            dataScope = EndpointOwnership.DataScope.COMPANY,
            lifecycle = EndpointOwnership.Lifecycle.DEPRECATED
    )
    @ResponseBody
    public Company getCompanyById(@RequestParam("id") @Positive int id,
                                  Principal principal) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                id,
                null,
                "company.settings.read"
        );
        return companyService.getCompanyById(id);
    }

    @RequestMapping(value = "{id}/getBranchesByCompanyId", method = RequestMethod.GET)
    @Deprecated(forRemoval = true)
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.INTERNAL,
            owner = "legacy-platform-company-branches",
            capability = "company.settings.read",
            dataScope = EndpointOwnership.DataScope.COMPANY,
            lifecycle = EndpointOwnership.Lifecycle.DEPRECATED
    )
    @ResponseBody
    public ArrayList<Branch> getBranchesByCompanyId(@PathVariable("id") @Positive int id,
                                                    Principal principal) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                id,
                null,
                "company.settings.read"
        );
        return branchService.getBranchesByCompanyId(id);
    }

    @PostMapping("/AddBranch")
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.COMPANY_UI,
            owner = "company-branch-management",
            capability = "company.settings.edit",
            dataScope = EndpointOwnership.DataScope.COMPANY
    )
    public ResponseEntity<BranchCreationResponse> createBranch(@Valid @RequestBody CreateBranchRequest body,
                                                               Principal principal) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                body.getCompanyId(),
                null,
                "company.settings.edit"
        );
        BranchCreationResponse response = branchService.createBillableBranch(body, principal.getName());
        HttpStatus status = response.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(response);
    }

    @GetMapping("/{companyId}/{branchId}/onboarding")
    public BranchOnboardingResponse getBranchOnboarding(@PathVariable("companyId") @Positive int companyId,
                                                        @PathVariable("branchId") @Positive int branchId,
                                                        Principal principal) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(), companyId, branchId, "company.settings.read");
        return branchOnboardingService.getOnboarding(companyId, branchId);
    }

    @PutMapping("/{companyId}/{branchId}/onboarding/{stepKey}")
    public BranchOnboardingResponse updateBranchOnboardingStep(
            @PathVariable("companyId") @Positive int companyId,
            @PathVariable("branchId") @Positive int branchId,
            @PathVariable("stepKey") String stepKey,
            @Valid @RequestBody BranchOnboardingStepUpdateRequest request,
            Principal principal) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(), companyId, branchId, "company.settings.edit");
        return branchOnboardingService.updateStep(
                companyId, branchId, stepKey, request.getStatus(), principal.getName());
    }

    @RequestMapping(value = "/isActive/{branchId}", method = RequestMethod.GET)
    @ResponseBody
    public ResponseEntity<Object> isActiveBranch(@PathVariable("branchId") @Positive int branchId,
                                                 Principal principal) {
        Branch branch = branchService.getBranchById(branchId);
        int companyId = branch.getBranchOfCompanyId();
        boolean canReadSettings = authorizationService.hasAuthenticatedCapability(
                principal.getName(), companyId, branchId, "company.settings.read");
        if (!canReadSettings) {
            authorizationService.assertAuthenticatedCapability(
                    principal.getName(), companyId, branchId, "pos.sale.create");
        }

        Map<String, Object> details = subscriptionService.isActive(branchId);
        if (!canReadSettings) {
            // Checkout needs the branch gate, never the subscription or billing details.
            Map<String, Object> status = new java.util.HashMap<>();
            status.put("active", Boolean.TRUE.equals(details.get("active")));
            status.put("tenantStatus", details.get("tenantStatus"));
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(status);
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(details);
    }

    @RequestMapping(value = "/{tenantId}/{branchId}/settings", method = RequestMethod.GET)
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.BRANCH_UI,
            owner = "branch-settings-editor",
            capability = "company.settings.read",
            dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH
    )
    @ResponseBody
    public BranchSettingsBundleResponse getBranchSettings(@PathVariable("tenantId") @Positive int tenantId,
                                                          @PathVariable("branchId") @Positive int branchId,
                                                          Principal principal) {
        return branchSettingsService.getBranchSettingsForAuthenticatedUser(principal.getName(), tenantId, branchId);
    }

    @RequestMapping(value = "/{tenantId}/{branchId}/settings", method = RequestMethod.PUT)
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.BRANCH_UI,
            owner = "branch-settings-editor",
            capability = "company.settings.edit",
            dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH
    )
    @ResponseBody
    public BranchSettingsBundleResponse saveBranchSettings(@PathVariable("tenantId") @Positive int tenantId,
                                                           @PathVariable("branchId") @Positive int branchId,
                                                           @Valid @RequestBody BranchSettingsBatchUpdateRequest request,
                                                           Principal principal) {
        return branchSettingsService.saveBranchSettingsForAuthenticatedUser(principal.getName(), tenantId, branchId, request);
    }
}
