package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Config.EndpointOwnership;
import com.example.valueinsoftbackend.Model.Billing.CompanySubscriptionOperationsModels.BranchUsageItem;
import com.example.valueinsoftbackend.Model.Billing.CompanySubscriptionOperationsModels.LedgerItem;
import com.example.valueinsoftbackend.Model.Billing.CompanySubscriptionOperationsModels.Page;
import com.example.valueinsoftbackend.Model.Billing.CompanySubscriptionOperationsModels.PaymentItem;
import com.example.valueinsoftbackend.Model.Billing.CompanySubscriptionOperationsModels.Summary;
import com.example.valueinsoftbackend.Service.billing.CompanySubscriptionOperationsService;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.time.LocalDate;

@RestController
@Validated
@RequestMapping("/api/companies/{companyId}/subscription-operations")
@EndpointOwnership(
        consumer = EndpointOwnership.Consumer.COMPANY_UI,
        owner = "company-subscription-operations",
        capability = "company.settings.read",
        dataScope = EndpointOwnership.DataScope.COMPANY
)
public class CompanySubscriptionOperationsController {

    private final CompanySubscriptionOperationsService service;

    public CompanySubscriptionOperationsController(CompanySubscriptionOperationsService service) {
        this.service = service;
    }

    @GetMapping("/summary")
    public Summary summary(Principal principal,
                           @PathVariable @Positive int companyId,
                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                           @RequestParam(required = false) String currencyCode) {
        return service.summary(principal.getName(), companyId, from, to, currencyCode);
    }

    @GetMapping("/ledger")
    public Page<LedgerItem> ledger(Principal principal,
                                   @PathVariable @Positive int companyId,
                                   @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                   @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                   @RequestParam(required = false) String currencyCode,
                                   @RequestParam(required = false) String direction,
                                   @RequestParam(required = false) String transactionType,
                                   @RequestParam(required = false) @Positive Integer branchId,
                                   @RequestParam(required = false) String search,
                                   @RequestParam(required = false) @Positive Integer page,
                                   @RequestParam(required = false) @Positive Integer size) {
        return service.ledger(principal.getName(), companyId, from, to, currencyCode, direction,
                transactionType, branchId, search, page, size);
    }

    @GetMapping("/payments")
    public Page<PaymentItem> payments(Principal principal,
                                      @PathVariable @Positive int companyId,
                                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                      @RequestParam(required = false) String currencyCode,
                                      @RequestParam(required = false) String status,
                                      @RequestParam(required = false) String kind,
                                      @RequestParam(required = false) @Positive Integer branchId,
                                      @RequestParam(required = false) String search,
                                      @RequestParam(required = false) @Positive Integer page,
                                      @RequestParam(required = false) @Positive Integer size) {
        return service.payments(principal.getName(), companyId, from, to, currencyCode, status,
                kind, branchId, search, page, size);
    }

    @GetMapping("/branches")
    public Page<BranchUsageItem> branches(Principal principal,
                                          @PathVariable @Positive int companyId,
                                          @RequestParam(required = false) String currencyCode,
                                          @RequestParam(required = false) String status,
                                          @RequestParam(required = false) String search,
                                          @RequestParam(required = false) @Positive Integer page,
                                          @RequestParam(required = false) @Positive Integer size) {
        return service.branches(principal.getName(), companyId, currencyCode, status, search, page, size);
    }
}
