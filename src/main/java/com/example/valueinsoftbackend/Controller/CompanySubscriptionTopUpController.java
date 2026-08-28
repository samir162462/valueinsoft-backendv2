package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Config.EndpointOwnership;
import com.example.valueinsoftbackend.Model.Billing.BillingInstaPayReceiptResponse;
import com.example.valueinsoftbackend.Service.billing.BillingInstaPayReceiptService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.security.Principal;

@RestController
@Validated
@RequestMapping("/api/companies/{companyId}/subscription-operations")
@EndpointOwnership(
        consumer = EndpointOwnership.Consumer.COMPANY_UI,
        owner = "company-subscription-operations",
        capability = "company.settings.edit",
        dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH
)
public class CompanySubscriptionTopUpController {

    private final BillingInstaPayReceiptService instaPayReceiptService;

    public CompanySubscriptionTopUpController(BillingInstaPayReceiptService instaPayReceiptService) {
        this.instaPayReceiptService = instaPayReceiptService;
    }

    @PostMapping(value = "/instapay-receipts", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<BillingInstaPayReceiptResponse> submitInstaPayReceipt(
            Principal principal,
            @PathVariable @Positive int companyId,
            @RequestParam @Positive int branchId,
            @RequestParam @Positive BigDecimal expectedAmount,
            @RequestParam(required = false) @Positive BigDecimal extractedAmount,
            @RequestParam(required = false) BigDecimal ocrConfidence,
            @RequestParam(required = false) String receiptReference,
            @RequestParam @NotBlank String idempotencyKey,
            @RequestParam(required = false) String note,
            @RequestPart("file") MultipartFile file) {
        BillingInstaPayReceiptResponse response = instaPayReceiptService.submit(
                principal.getName(),
                companyId,
                branchId,
                expectedAmount,
                extractedAmount,
                ocrConfidence,
                receiptReference,
                idempotencyKey,
                note,
                file
        );
        return ResponseEntity.status(response.idempotentReplay() ? HttpStatus.OK : HttpStatus.CREATED).body(response);
    }
}
