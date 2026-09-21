package com.example.valueinsoftbackend.Controller;

import lombok.extern.slf4j.Slf4j;

import com.example.valueinsoftbackend.Config.EndpointOwnership;
import com.example.valueinsoftbackend.Model.Company;
import com.example.valueinsoftbackend.Model.Request.CreateCompanyRequest;
import com.example.valueinsoftbackend.Model.Request.UpdateCompanyImageRequest;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.Service.company.CompanyService;
import com.example.valueinsoftbackend.Service.platform.PlatformAuthorizationService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;


import java.security.Principal;
import java.util.ArrayList;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;


@RestController
@Validated
@RequestMapping("/Company")

@Slf4j
public class CompanyController {

    private final CompanyService companyService;
    private final AuthorizationService authorizationService;
    private final PlatformAuthorizationService platformAuthorizationService;

    public CompanyController(CompanyService companyService,
                             AuthorizationService authorizationService,
                             PlatformAuthorizationService platformAuthorizationService) {
        this.companyService = companyService;
        this.authorizationService = authorizationService;
        this.platformAuthorizationService = platformAuthorizationService;
    }

    @RequestMapping(value = "/getCompany", method = RequestMethod.GET)
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.COMPANY_UI,
            owner = "company-session-bootstrap",
            capability = "profile.self.read",
            dataScope = EndpointOwnership.DataScope.COMPANY
    )
    @ResponseBody
    public Company getPersonsByNames(
            @RequestParam("id") String id,
            Principal principal

    ) {
        authorizationService.assertSelfCapability(
                principal.getName(),
                id,
                "profile.self.read"
        );
        return companyService.getCompanyForOwnerUserName(id);
    }


    @RequestMapping(value = "/getAllCompanies", method = RequestMethod.GET)
    @Deprecated(forRemoval = true)
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.INTERNAL,
            owner = "legacy-platform-company-list",
            capability = "platform.company.read",
            dataScope = EndpointOwnership.DataScope.PLATFORM,
            lifecycle = EndpointOwnership.Lifecycle.DEPRECATED
    )
    @ResponseBody
    public ArrayList<Company> getAllCompanies(
            Principal principal
    ) {
        platformAuthorizationService.requirePlatformCapability(
                principal.getName(), "platform.company.read");
        return companyService.getAllCompanies();
    }



    //getCompanyAndBranchesByUserName
    @RequestMapping(value = "/getCompanyAndBranchesByUserName", method = RequestMethod.GET)
    @ResponseBody
    public Company CompanyAndBranchesByUserName(
            @RequestParam("id") String id,
            Principal principal

    ) {
        authorizationService.assertSelfCapability(
                principal.getName(),
                id,
                "profile.self.read"
        );
        return companyService.getCompanyAndBranchesByUserName(id);
    }

    @RequestMapping(value = "/getCompanyById", method = RequestMethod.GET)
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.COMPANY_UI,
            owner = "company-settings",
            capability = "company.settings.read",
            dataScope = EndpointOwnership.DataScope.COMPANY
    )
    @ResponseBody
    public Company getCompanyById(
            @RequestParam("id") @Positive int id,
            Principal principal

    ) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                id,
                null,
                "company.settings.read"
        );
        return companyService.getCompanyById(id);
    }

    @PostMapping("/saveCompany")
    @EndpointOwnership(
            consumer = EndpointOwnership.Consumer.PUBLIC,
            owner = "public-company-onboarding",
            capability = "anonymous.company.register",
            dataScope = EndpointOwnership.DataScope.PUBLIC
    )
    public Company newCompany(@Valid @RequestBody CreateCompanyRequest request, Principal principal) {
        return companyService.createCompany(request, principal == null ? null : principal.getName());

    }

    @PutMapping("/updateImg/{companyId}")
    public ResponseEntity<String> updateImg(@PathVariable @Positive int companyId,
                                            Principal principal,
                                            @Valid @RequestBody UpdateCompanyImageRequest requestBody) {
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                companyId,
                null,
                "company.settings.edit"
        );
        companyService.updateCompanyImage(companyId, requestBody.getImgFile());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body("Image Changed!");
    }

}
