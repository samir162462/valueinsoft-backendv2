package com.example.valueinsoftbackend.companyinsights.lifecycle;

import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.Model.Company;
import com.example.valueinsoftbackend.companyinsights.config.CompanyInsightThresholds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Resolving a company's insight thresholds, and what an unconfigured company gets instead.
 *
 * <p>Most companies will never open the insight settings screen, so the defaults path is the one
 * that actually runs in production — which makes the values it invents worth pinning. Two of them
 * are decisions rather than placeholders: AI enrichment is on, and the day boundary is Cairo.
 *
 * <p>The currency lookup is best-effort by design. It reaches into {@code DbCompany} purely to
 * make the default less wrong, so a failure there falls back rather than propagating: thresholds
 * are read on the insight generation path, and losing the whole run because a currency could not
 * be read would be a poor trade.
 */
class CompanyInsightSettingsServiceTest {

    private static final long COMPANY_ID = 7L;

    private CompanyInsightSettingsRepository settingsRepository;
    private DbCompany dbCompany;
    private CompanyInsightSettingsService service;

    @BeforeEach
    void setUp() {
        settingsRepository = Mockito.mock(CompanyInsightSettingsRepository.class);
        dbCompany = Mockito.mock(DbCompany.class);
        service = new CompanyInsightSettingsService(settingsRepository, dbCompany);
    }

    // ---------------------------------------------------------------------
    // Stored settings win
    // ---------------------------------------------------------------------

    @Test
    void aStoredRowIsReturnedUnchangedAndTheCompanyIsNotConsulted() {
        // When settings exist there is nothing to derive, so the company lookup must not happen —
        // this is on the insight generation path and runs per company per cycle.
        CompanyInsightThresholds stored = CompanyInsightThresholds.defaults(COMPANY_ID, "USD", "Europe/London");
        when(settingsRepository.find(COMPANY_ID)).thenReturn(Optional.of(stored));

        assertSame(stored, service.resolve(COMPANY_ID));

        verify(dbCompany, never()).getCompanyById(anyInt());
    }

    @Test
    void savingDelegatesToTheRepositoryAndReturnsWhatItPersisted() {
        // The repository's return is used rather than the argument, so a save that normalises or
        // stamps anything is reflected back to the caller.
        CompanyInsightThresholds requested = CompanyInsightThresholds.defaults(COMPANY_ID, "USD", "Europe/London");
        CompanyInsightThresholds persisted = CompanyInsightThresholds.defaults(COMPANY_ID, "USD", "Europe/London");
        when(settingsRepository.save(requested)).thenReturn(persisted);

        assertSame(persisted, service.save(requested));
    }

    // ---------------------------------------------------------------------
    // The defaults an unconfigured company gets
    // ---------------------------------------------------------------------

    @Test
    void anUnconfiguredCompanyInheritsItsOwnCurrency() {
        // The one piece of per-company truth the defaults can reach for. Without it every
        // monetary threshold would be quoted in the wrong unit for a non-EGP tenant.
        when(settingsRepository.find(COMPANY_ID)).thenReturn(Optional.empty());
        when(dbCompany.getCompanyById((int) COMPANY_ID)).thenReturn(company("USD"));

        assertEquals("USD", service.resolve(COMPANY_ID).currencyCode());
    }

    @Test
    void aCompanyWithNoCurrencyRecordedFallsBackToEgp() {
        when(settingsRepository.find(COMPANY_ID)).thenReturn(Optional.empty());
        when(dbCompany.getCompanyById((int) COMPANY_ID)).thenReturn(company(null));

        assertEquals("EGP", service.resolve(COMPANY_ID).currencyCode());
    }

    @Test
    void aBlankCurrencyIsTreatedAsAbsentRatherThanStored() {
        when(settingsRepository.find(COMPANY_ID)).thenReturn(Optional.empty());
        when(dbCompany.getCompanyById((int) COMPANY_ID)).thenReturn(company("   "));

        assertEquals("EGP", service.resolve(COMPANY_ID).currencyCode());
    }

    @Test
    void anUnknownCompanyStillYieldsUsableDefaults() {
        // A missing company is not an error here: the caller wants thresholds, and thresholds
        // without a currency are still better than a failed insight run.
        when(settingsRepository.find(COMPANY_ID)).thenReturn(Optional.empty());
        when(dbCompany.getCompanyById((int) COMPANY_ID)).thenReturn(null);

        assertEquals("EGP", service.resolve(COMPANY_ID).currencyCode());
        assertEquals(COMPANY_ID, service.resolve(COMPANY_ID).companyId());
    }

    @Test
    void aFailedCompanyLookupDegradesToDefaultsRatherThanFailingTheRun() {
        // Deliberate, and correct for where this sits: resolve() is called on the generation path,
        // so a database hiccup reading the currency should cost the tenant a currency label, not
        // the whole insight cycle.
        when(settingsRepository.find(COMPANY_ID)).thenReturn(Optional.empty());
        when(dbCompany.getCompanyById((int) COMPANY_ID))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"));

        assertEquals("EGP", service.resolve(COMPANY_ID).currencyCode());
    }

    @Test
    void aCompanyIdTooLargeForAnIntLosesTheCurrencyButNotTheThresholds() {
        // Math.toIntExact throws ArithmeticException, which is a RuntimeException and so lands in
        // the same catch as a database failure. The id itself is a long throughout the insight
        // module, so the narrowing is only needed to reach the older DbCompany API.
        long tooLarge = ((long) Integer.MAX_VALUE) + 1L;
        when(settingsRepository.find(tooLarge)).thenReturn(Optional.empty());

        CompanyInsightThresholds thresholds = service.resolve(tooLarge);

        assertEquals("EGP", thresholds.currencyCode());
        assertEquals(tooLarge, thresholds.companyId());
        verify(dbCompany, never()).getCompanyById(anyInt());
    }

    @Test
    void aiEnrichmentIsOnForCompaniesThatNeverConfiguredInsights() {
        // Recorded, not endorsed. `defaults(...)` sets aiEnrichmentEnabled to true, and this is
        // the path every company takes until someone opens the settings screen — so AI enrichment
        // is opt-out rather than opt-in. It is not unguarded: CompanyInsightEngineService gates
        // generation on a global kill switch and a per-run budget as well. But the per-company
        // default means spend can be incurred for a tenant that never asked for the feature, and
        // the plan already notes that the `company.insights.ai` capability which appears to govern
        // it is granted and never checked.
        when(settingsRepository.find(COMPANY_ID)).thenReturn(Optional.empty());
        when(dbCompany.getCompanyById((int) COMPANY_ID)).thenReturn(company("EGP"));

        assertTrue(service.resolve(COMPANY_ID).aiEnrichmentEnabled());
    }

    @Test
    void theDayBoundaryForAnUnconfiguredCompanyIsCairo() {
        // Recorded as a limitation rather than a defect: `Company` carries no timezone column, so
        // there is no per-company value to read and the literal is the only option available. It
        // still matters — every "today", "no sales in N minutes" and daily bucket in the insight
        // module is cut on this boundary, so a Gulf or European tenant has its trading day sliced
        // at Cairo midnight until someone saves settings with a timezone of their own. The
        // settings row can carry one; the default cannot.
        when(settingsRepository.find(COMPANY_ID)).thenReturn(Optional.empty());
        when(dbCompany.getCompanyById((int) COMPANY_ID)).thenReturn(company("SAR"));

        assertEquals("Africa/Cairo", service.resolve(COMPANY_ID).timezone());
    }

    @Test
    void theRemainingDefaultThresholdsAreTheDocumentedOnes() {
        // These are the numbers that decide what counts as a problem worth surfacing, so they are
        // pinned as a set: a quiet edit to any of them changes what every unconfigured tenant is
        // alerted about.
        when(settingsRepository.find(COMPANY_ID)).thenReturn(Optional.empty());
        when(dbCompany.getCompanyById((int) COMPANY_ID)).thenReturn(company("EGP"));

        CompanyInsightThresholds thresholds = service.resolve(COMPANY_ID);

        assertEquals(0, thresholds.lowPerformingBranchDeviationPct().compareTo(new BigDecimal("25.00")));
        assertEquals(7, thresholds.criticalStockCoverageDays());
        assertEquals(2, thresholds.lowStockMultiBranchCount());
        assertEquals(60, thresholds.deadStockNoSaleDays());
        assertEquals(0, thresholds.deadStockMinValue().compareTo(new BigDecimal("1000")));
        assertEquals(0, thresholds.marginDropPct().compareTo(new BigDecimal("5.00")));
        assertEquals(0, thresholds.materialSalesDropPct().compareTo(new BigDecimal("15.00")));
        assertEquals(180, thresholds.noSalesAlertDelayMinutes());
        assertEquals(28, thresholds.minHistoryDaysForComparison());
        assertEquals(30, thresholds.newBranchGraceDays());
        assertEquals(5, thresholds.maxActiveInsightsPerCategory());
        assertEquals(72, thresholds.insightCooldownHours());
    }

    @Test
    void aNewBranchIsGivenLongerToSettleThanTheComparisonWindowNeeds() {
        // 30 days of grace against 28 days of minimum history: a branch becomes comparable only
        // after it has stopped being new. Inverting the two would alert on branches that have not
        // yet accumulated enough history to be judged.
        when(settingsRepository.find(COMPANY_ID)).thenReturn(Optional.empty());
        when(dbCompany.getCompanyById((int) COMPANY_ID)).thenReturn(company("EGP"));

        CompanyInsightThresholds thresholds = service.resolve(COMPANY_ID);

        assertTrue(thresholds.newBranchGraceDays() >= thresholds.minHistoryDaysForComparison(),
                "a branch should leave its grace period already comparable");
    }

    @Test
    void resolveDoesNotPersistTheDefaultsItInvents() {
        // Defaults are computed per call, not written back — so a later change to the code
        // defaults reaches every unconfigured company rather than only new ones.
        when(settingsRepository.find(COMPANY_ID)).thenReturn(Optional.empty());
        when(dbCompany.getCompanyById((int) COMPANY_ID)).thenReturn(company("EGP"));

        service.resolve(COMPANY_ID);

        verify(settingsRepository, never()).save(Mockito.any());
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private Company company(String currency) {
        return new Company(
                (int) COMPANY_ID,
                "Acme Mobiles",
                Timestamp.valueOf("2026-01-01 00:00:00"),
                "PRO",
                0,
                currency,
                null,
                new ArrayList<>());
    }
}
