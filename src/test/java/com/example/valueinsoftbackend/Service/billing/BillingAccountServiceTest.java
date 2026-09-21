package com.example.valueinsoftbackend.Service.billing;

import com.example.valueinsoftbackend.DatabaseRequests.DbBillingWriteModels;
import com.example.valueinsoftbackend.Model.Company;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.sql.Timestamp;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A company's billing account is keyed by company *and currency*, so the currency string is
 * part of the account's identity rather than a display detail.
 *
 * That is what makes `normalizeCurrency` load-bearing. The lookup already compares
 * case-insensitively (`UPPER(currency_code) = UPPER(?)`), so casing alone is handled in SQL
 * — but `"le"` is a legacy alias for the Egyptian pound and does *not* upper-case to `"EGP"`.
 * If that mapping were dropped, a company stored as `le` would fail the lookup, create a
 * second account, and have its ledger silently split across two balances.
 */
class BillingAccountServiceTest {

    private static final int COMPANY_ID = 1074;

    private DbBillingWriteModels dbBillingWriteModels;
    private BillingAccountService service;

    @BeforeEach
    void setUp() {
        dbBillingWriteModels = mock(DbBillingWriteModels.class);
        service = new BillingAccountService(dbBillingWriteModels);
        when(dbBillingWriteModels.createBillingAccount(
                any(), anyInt(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(9001L);
    }

    /** The currency the service actually looked the account up by. */
    private String lookedUpCurrency() {
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(dbBillingWriteModels).findBillingAccountIdByCompanyIdAndCurrency(anyInt(), captor.capture());
        return captor.getValue();
    }

    // ── Idempotency ───────────────────────────────────────────────────────────────────

    @Test
    void returnsTheExistingAccountWithoutCreatingAnother() {
        when(dbBillingWriteModels.findBillingAccountIdByCompanyIdAndCurrency(COMPANY_ID, "EGP"))
                .thenReturn(4242L);

        assertEquals(4242L, service.ensureBillingAccount(company("EGP")));

        // "ensure" is called on every provisioning path; creating unconditionally would give
        // a company a fresh, empty ledger each time.
        verify(dbBillingWriteModels, never()).createBillingAccount(
                any(), anyInt(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void createsAnAccountWhenNoneExistsForThatCurrency() {
        when(dbBillingWriteModels.findBillingAccountIdByCompanyIdAndCurrency(anyInt(), anyString()))
                .thenReturn(null);

        assertEquals(9001L, service.ensureBillingAccount(company("EGP")));

        verify(dbBillingWriteModels).createBillingAccount(
                eq(COMPANY_ID), eq(COMPANY_ID), eq("TENANT-1074"), eq("EGP"),
                eq("ValueINSoft"), anyString());
    }

    @Test
    void usesTheCompanyIdAsItsOwnTenantId() {
        when(dbBillingWriteModels.findBillingAccountIdByCompanyIdAndCurrency(anyInt(), anyString()))
                .thenReturn(null);

        service.ensureBillingAccount(company("EGP"));

        // tenantId and companyId are the same value in this system. Pinned because the two
        // parameters are adjacent and both Integer-ish, so a transposition would compile.
        ArgumentCaptor<Integer> tenantId = ArgumentCaptor.forClass(Integer.class);
        ArgumentCaptor<Integer> companyId = ArgumentCaptor.forClass(Integer.class);
        verify(dbBillingWriteModels).createBillingAccount(
                tenantId.capture(), companyId.capture(), anyString(), anyString(), anyString(), anyString());
        assertEquals(COMPANY_ID, tenantId.getValue());
        assertEquals(COMPANY_ID, companyId.getValue());
    }

    // ── Currency normalization ────────────────────────────────────────────────────────

    /** Fresh service per assertion, since each one verifies a single lookup. */
    private String normalizedCurrencyFor(String stored) {
        DbBillingWriteModels db = mock(DbBillingWriteModels.class);
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        new BillingAccountService(db).ensureBillingAccount(company(stored));
        verify(db).findBillingAccountIdByCompanyIdAndCurrency(anyInt(), captor.capture());
        return captor.getValue();
    }

    @Test
    void defaultsAMissingCurrencyToEgp() {
        assertEquals("EGP", normalizedCurrencyFor(null));
        assertEquals("EGP", normalizedCurrencyFor(""));
        assertEquals("EGP", normalizedCurrencyFor("   "));
    }

    @Test
    void mapsTheLegacyPoundAliasesOntoEgp() {
        // "le" does not upper-case to "EGP", so the SQL's case-insensitive comparison cannot
        // rescue this one — without the alias the company gets a second, separate ledger.
        assertEquals("EGP", normalizedCurrencyFor("le"));
        assertEquals("EGP", normalizedCurrencyFor("LE"));
        assertEquals("EGP", normalizedCurrencyFor("Le"));
        assertEquals("EGP", normalizedCurrencyFor("egp"));
        assertEquals("EGP", normalizedCurrencyFor("EGP"));
    }

    @Test
    void trimsAndUpperCasesEveryOtherCurrency() {
        assertEquals("USD", normalizedCurrencyFor("usd"));
        assertEquals("USD", normalizedCurrencyFor("Usd"));
        assertEquals("EUR", normalizedCurrencyFor("  eur  "));
    }

    @Test
    void createsTheAccountUnderTheNormalizedCurrencyNotTheRawOne() {
        when(dbBillingWriteModels.findBillingAccountIdByCompanyIdAndCurrency(anyInt(), anyString()))
                .thenReturn(null);

        service.ensureBillingAccount(company("le"));

        // Looking up normalized but storing raw would make the account unfindable next time,
        // which is the same split-ledger outcome by a different route.
        verify(dbBillingWriteModels).createBillingAccount(
                any(), anyInt(), anyString(), eq("EGP"), anyString(), anyString());
    }

    private Company company(String currency) {
        return new Company(
                COMPANY_ID,
                "ValueINSoft",
                Timestamp.valueOf("2026-01-01 00:00:00"),
                "pro",
                2500,
                currency,
                "logo.png",
                new ArrayList<>());
    }
}
