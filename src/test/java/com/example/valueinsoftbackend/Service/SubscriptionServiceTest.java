package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.Config.BillingProperties;
import com.example.valueinsoftbackend.DatabaseRequests.DbBillingWriteModels;
import com.example.valueinsoftbackend.DatabaseRequests.DbBranch;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.DatabaseRequests.DbModernSubscription;
import com.example.valueinsoftbackend.DatabaseRequests.DbTenants;
import com.example.valueinsoftbackend.Model.Branch;
import com.example.valueinsoftbackend.Service.billing.BillingAccountService;
import com.example.valueinsoftbackend.Service.billing.BillingEntitlementService;
import com.example.valueinsoftbackend.Service.billing.BillingInvoicePaymentService;
import com.example.valueinsoftbackend.Service.branch.BranchSubscriptionService;
import com.example.valueinsoftbackend.Service.payment.PaymentAttemptService;
import com.example.valueinsoftbackend.Service.payment.PaymentProvider;
import com.example.valueinsoftbackend.Service.payment.PaymentProviderResolver;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SubscriptionServiceTest {
    @Test
    void egyptianBranchFeeDoesNotUseCompanyPlanPrice() {
        var company = mock(com.example.valueinsoftbackend.Model.Company.class);
        when(company.getEstablishPrice()).thenReturn(3999);
        for (String currency : new String[]{"EGP", "le", " LE ", null}) {
            when(company.getCurrency()).thenReturn(currency);
            org.junit.jupiter.api.Assertions.assertEquals(java.math.BigDecimal.valueOf(500),
                    SubscriptionService.resolveDefaultBranchSubscriptionAmount(company));
        }
    }

    @Test
    void successfulFirstBranchPaymentCompletesTenantOnboarding() {
        DbModernSubscription subscriptions = mock(DbModernSubscription.class);
        DbBranch branches = mock(DbBranch.class);
        BillingEntitlementService entitlements = mock(BillingEntitlementService.class);
        PaymentProviderResolver providerResolver = mock(PaymentProviderResolver.class);
        PaymentProvider provider = mock(PaymentProvider.class);
        BusinessPackageCatalogService packages = mock(BusinessPackageCatalogService.class);
        BillingProperties billingProperties = mock(BillingProperties.class);

        when(providerResolver.getActiveProvider()).thenReturn(provider);
        when(provider.getProviderCode()).thenReturn("paymob");
        when(subscriptions.getBranchIdByExternalOrderId("paymob", "441")).thenReturn(1074);
        when(subscriptions.getBranchActiveState(1074, 0)).thenReturn(Map.of("active", true));
        when(branches.getBranchById(1074)).thenReturn(new Branch(1074, 1095, "Main", "Cairo", null));

        SubscriptionService service = new SubscriptionService(
                subscriptions,
                mock(DbBillingWriteModels.class),
                mock(DbCompany.class),
                branches,
                mock(DbTenants.class),
                mock(BillingAccountService.class),
                mock(InvoiceService.class),
                mock(PaymentAttemptService.class),
                mock(BranchSubscriptionService.class),
                entitlements,
                providerResolver,
                mock(BillingInvoicePaymentService.class),
                billingProperties,
                packages
        );

        service.markBranchSubscriptionStatusSuccess(441);

        verify(entitlements).recordActivated(1074, "441");
        verify(packages).completeTenantOnboardingAfterBilling(1095, 1074);
    }
}
