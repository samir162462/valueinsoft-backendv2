package com.example.valueinsoftbackend.Model.Billing;

import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
public class BillingPaymentInitiationRequest {
    private String idempotencyKey;
    private Boolean checkoutFallbackEnabled;
    private String reason;

    public BillingPaymentInitiationRequest(String idempotencyKey, Boolean checkoutFallbackEnabled) {
        this(idempotencyKey, checkoutFallbackEnabled, null);
    }

    public BillingPaymentInitiationRequest(String idempotencyKey, Boolean checkoutFallbackEnabled, String reason) {
        this.idempotencyKey = idempotencyKey;
        this.checkoutFallbackEnabled = checkoutFallbackEnabled;
        this.reason = reason;
    }
}
