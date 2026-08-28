package com.example.valueinsoftbackend.Service.billing;

import com.example.valueinsoftbackend.DatabaseRequests.DbCompanySubscriptionOperations;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompanySubscriptionOperations.AccountSnapshot;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompanySubscriptionOperations.SummaryAmounts;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Billing.CompanySubscriptionOperationsModels.Page;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CompanySubscriptionOperationsServiceTest {

    private DbCompanySubscriptionOperations repository;
    private AuthorizationService authorizationService;
    private CompanySubscriptionOperationsService service;

    @BeforeEach
    void setUp() {
        repository = mock(DbCompanySubscriptionOperations.class);
        authorizationService = mock(AuthorizationService.class);
        service = new CompanySubscriptionOperationsService(repository, authorizationService);
    }

    @Test
    void summaryUsesCompanyScopedAuthorizationAndAuthoritativeAmounts() {
        when(repository.findAccount(42, "EGP"))
                .thenReturn(new AccountSnapshot("active", new BigDecimal("1750.00")));
        when(repository.findSummaryAmounts(eq(42), eq("EGP"), any(), any()))
                .thenReturn(new SummaryAmounts(
                        new BigDecimal("2000.00"),
                        new BigDecimal("2100.00"),
                        new BigDecimal("250.00"),
                        new BigDecimal("500.00"),
                        new BigDecimal("300.00"),
                        3,
                        4,
                        2,
                        1
                ));

        var result = service.summary("owner : Owner", 42,
                LocalDate.of(2026, 7, 1), LocalDate.of(2026, 8, 9), "EGP");

        assertEquals(new BigDecimal("1750.00"), result.availableBalance());
        assertEquals(new BigDecimal("250.00"), result.subscriptionBalanceDeductions());
        assertEquals(3, result.activeBranches());
        verify(authorizationService).assertAuthenticatedCapability(
                "owner : Owner", 42, null, "company.settings.read");
    }

    @Test
    void ledgerRejectsBranchOutsideCompany() {
        when(repository.branchBelongsToCompany(42, 999)).thenReturn(false);

        assertThrows(ApiException.class, () -> service.ledger(
                "owner : Owner", 42, null, null, "EGP", null,
                null, 999, null, 1, 20));
    }

    @Test
    void paymentsSanitizePaginationAndNormalizeFilters() {
        when(repository.branchBelongsToCompany(42, 7)).thenReturn(true);
        when(repository.findPayments(eq(42), eq("EGP"), any(), any(), eq("FAILED"),
                eq("TOP_UP"), eq(7), eq("ref"), eq(1), eq(100)))
                .thenReturn(new Page<>(List.of(), 1, 100, 0, 0));

        service.payments("owner : Owner", 42, null, null, "le", "failed",
                "top_up", 7, "ref", 0, 500);

        verify(repository).findPayments(eq(42), eq("EGP"), any(), any(), eq("FAILED"),
                eq("TOP_UP"), eq(7), eq("ref"), eq(1), eq(100));
    }
}
