package com.example.valueinsoftbackend.Service.billing;

import com.example.valueinsoftbackend.DatabaseRequests.DbBillingWriteModels;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class BillingEntitlementService {

    /**
     * `metadata_json` is a JSONB column, so anything written to it has to parse. These
     * payloads used to be built by string concatenation, which was fine for the numeric
     * ids but not for `externalOrderId`: that value arrives from the payment provider, and
     * a single quote or backslash in it produced malformed JSON that Postgres rejects.
     *
     * The failure mode was the bad one — the customer has paid, the provider has confirmed,
     * and the entitlement activation is what blows up. Serializing properly removes the
     * whole class of problem rather than escaping one field.
     */
    private static final ObjectMapper METADATA_MAPPER = new ObjectMapper();

    private final DbBillingWriteModels dbBillingWriteModels;

    public BillingEntitlementService(DbBillingWriteModels dbBillingWriteModels) {
        this.dbBillingWriteModels = dbBillingWriteModels;
    }

    private static String metadata(Object... keyValuePairs) {
        Map<String, Object> payload = new LinkedHashMap<>();
        for (int index = 0; index + 1 < keyValuePairs.length; index += 2) {
            payload.put(String.valueOf(keyValuePairs[index]), keyValuePairs[index + 1]);
        }
        try {
            return METADATA_MAPPER.writeValueAsString(payload);
        } catch (JsonProcessingException exception) {
            // Only reachable if a caller passes something Jackson cannot serialize. An empty
            // object still satisfies the NOT NULL JSONB column, so the entitlement event is
            // recorded with its states intact rather than the whole settlement failing over
            // a metadata field that is diagnostic rather than authoritative.
            return "{}";
        }
    }

    public void recordPendingPayment(int branchId, long branchSubscriptionId, long billingInvoiceId) {
        dbBillingWriteModels.createEntitlementEvent(
                branchId,
                branchSubscriptionId,
                billingInvoiceId,
                "subscription_pending_payment",
                null,
                "pending_payment",
                "branch_subscription_created",
                metadata("branchSubscriptionId", branchSubscriptionId, "billingInvoiceId", billingInvoiceId)
        );
    }

    public void recordActivated(int branchId, String externalOrderId) {
        dbBillingWriteModels.createEntitlementEvent(
                branchId,
                null,
                null,
                "subscription_paid",
                "pending_payment",
                "active",
                "provider_payment_success",
                metadata("externalOrderId", externalOrderId)
        );
    }

    public void recordPendingRenewal(int branchId,
                                     long branchSubscriptionId,
                                     long billingInvoiceId,
                                     long previousBranchSubscriptionId) {
        dbBillingWriteModels.createEntitlementEvent(
                branchId,
                branchSubscriptionId,
                billingInvoiceId,
                "subscription_renewal_pending_payment",
                "active",
                "pending_payment",
                "renewal_invoice_generated",
                metadata("previousBranchSubscriptionId", previousBranchSubscriptionId)
        );
    }

    public void recordPastDue(int branchId,
                              long branchSubscriptionId,
                              long billingInvoiceId,
                              int attemptNumber) {
        dbBillingWriteModels.createEntitlementEvent(
                branchId,
                branchSubscriptionId,
                billingInvoiceId,
                "subscription_past_due",
                "pending_payment",
                "past_due",
                "dunning_attempt_" + attemptNumber,
                metadata("attemptNumber", attemptNumber)
        );
    }

    public void recordManualStateChange(int branchId,
                                        Long branchSubscriptionId,
                                        Long billingInvoiceId,
                                        String fromState,
                                        String toState,
                                        String reasonCode,
                                        String metadataJson) {
        dbBillingWriteModels.createEntitlementEvent(
                branchId,
                branchSubscriptionId,
                billingInvoiceId,
                "subscription_manual_billing_adjustment",
                fromState,
                toState,
                reasonCode,
                metadataJson
        );
    }
}
