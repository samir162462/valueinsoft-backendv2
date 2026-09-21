package com.example.valueinsoftbackend.companyinsights.engine;

import com.example.valueinsoftbackend.companyinsights.ai.CompanyInsightAiNarrativeService;
import com.example.valueinsoftbackend.companyinsights.config.CompanyInsightProperties;
import com.example.valueinsoftbackend.companyinsights.config.CompanyInsightThresholds;
import com.example.valueinsoftbackend.companyinsights.config.InsightRole;
import com.example.valueinsoftbackend.companyinsights.config.InsightType;
import com.example.valueinsoftbackend.companyinsights.config.Severity;
import com.example.valueinsoftbackend.companyinsights.lifecycle.CompanyInsightRepository;
import com.example.valueinsoftbackend.companyinsights.lifecycle.CompanyInsightSettingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The deterministic insight run: evaluate every rule, rank and cap the results, persist, then
 * optionally spend AI budget narrating the ones that surfaced.
 *
 * <p>Three properties are load-bearing and pinned here. A rule that throws must not take the run
 * with it, because the rules are independent and one bad query should cost one category rather
 * than a company's whole insight set. Suppression must persist rather than discard — the capped
 * candidates are still written, just marked, so the API can hide them without the next run
 * rediscovering them from scratch. And AI enrichment sits behind two independent gates plus a
 * budget, because it is the only part of this that costs money per call.
 *
 * <p>The budget is where it goes wrong: see
 * {@link #aFailingAiProviderIsCalledOncePerCandidateBecauseTheBudgetCountsSuccesses}.
 */
class CompanyInsightEngineServiceTest {

    private static final int COMPANY_ID = 7;
    private static final LocalDate AS_OF = LocalDate.of(2026, 9, 13);

    private CompanyInsightSettingsService settingsService;
    private CompanyInsightRepository insightRepository;
    private CompanyInsightProperties properties;
    private CompanyInsightAiNarrativeService narrativeService;

    @BeforeEach
    void setUp() {
        settingsService = Mockito.mock(CompanyInsightSettingsService.class);
        insightRepository = Mockito.mock(CompanyInsightRepository.class);
        narrativeService = Mockito.mock(CompanyInsightAiNarrativeService.class);

        // Real properties: a bare mock reports every budget as 0, which would disable the very
        // paths these tests exist to exercise.
        properties = new CompanyInsightProperties();

        when(settingsService.resolve(COMPANY_ID)).thenReturn(thresholds(true, 5));
        when(insightRepository.upsertDetected(any(), anyInt())).thenReturn(1);
        when(narrativeService.globallyEnabled()).thenReturn(false);
    }

    // ---------------------------------------------------------------------
    // Rule execution
    // ---------------------------------------------------------------------

    @Test
    void everyRuleContributesItsCandidates() {
        CompanyInsightEngineService service = engine(
                ruleReturning(candidate(InsightType.LOW_PERFORMING_BRANCH, "a", 50, InsightRole.PRIMARY)),
                ruleReturning(candidate(InsightType.COMPANY_WIDE_LOW_STOCK, "b", 40, InsightRole.PRIMARY)));

        assertEquals(2, service.generateForCompany(COMPANY_ID, AS_OF));

        verify(insightRepository, times(2)).upsertDetected(any(), anyInt());
    }

    @Test
    void aRuleThatThrowsIsSkippedAndTheRestStillRun() {
        // Rules are independent queries over different data. One failing should cost its own
        // category, not the company's entire insight set for the day.
        CompanyInsightRule broken = context -> {
            throw new IllegalStateException("bad query");
        };
        CompanyInsightEngineService service = engine(
                broken,
                ruleReturning(candidate(InsightType.COMPANY_WIDE_LOW_STOCK, "b", 40, InsightRole.PRIMARY)));

        assertEquals(1, service.generateForCompany(COMPANY_ID, AS_OF));
    }

    @Test
    void aRunWhereEveryRuleFailsPersistsNothingAndStillReturnsCleanly() {
        // Recorded as a consequence worth knowing: a permanently broken rule set produces zero
        // insights indefinitely, and the only trace is a WARN per rule per run. Nothing escalates.
        CompanyInsightRule broken = context -> {
            throw new IllegalStateException("bad query");
        };
        CompanyInsightEngineService service = engine(broken, broken);

        assertEquals(0, service.generateForCompany(COMPANY_ID, AS_OF));

        verify(insightRepository, never()).upsertDetected(any(), anyInt());
    }

    @Test
    void everyRuleSeesTheSameCompanyThresholdsAndDate() {
        List<CompanyInsightRule.RuleContext> seen = new ArrayList<>();
        CompanyInsightRule capturing = context -> {
            seen.add(context);
            return List.of();
        };
        CompanyInsightEngineService service = engine(capturing, capturing);

        service.generateForCompany(COMPANY_ID, AS_OF);

        assertEquals(2, seen.size());
        assertEquals(COMPANY_ID, seen.get(0).companyId());
        assertEquals(AS_OF, seen.get(0).asOfDate());
        // Settings are resolved once for the run, not per rule.
        verify(settingsService, times(1)).resolve(COMPANY_ID);
    }

    // ---------------------------------------------------------------------
    // Correlation and suppression
    // ---------------------------------------------------------------------

    @Test
    void candidatesBeyondThePerCategoryCapAreSuppressedRatherThanDropped() {
        // Still written, just marked — so the API can hide them while the next run does not have
        // to rediscover them, and an operator can see what was crowded out.
        when(settingsService.resolve(COMPANY_ID)).thenReturn(thresholds(false, 2));
        CompanyInsightEngineService service = engine(ruleReturning(
                candidate(InsightType.LOW_PERFORMING_BRANCH, "a", 90, InsightRole.PRIMARY),
                candidate(InsightType.LOW_PERFORMING_BRANCH, "b", 80, InsightRole.PRIMARY),
                candidate(InsightType.LOW_PERFORMING_BRANCH, "c", 70, InsightRole.PRIMARY)));

        assertEquals(3, service.generateForCompany(COMPANY_ID, AS_OF));

        List<InsightCandidate> persisted = capturedPersisted();
        assertEquals(3, persisted.size());
        assertEquals(InsightRole.SUPPRESSED, byKey(persisted, "c").role());
        assertEquals("CATEGORY_CAP", byKey(persisted, "c").suppressedReason());
    }

    @Test
    void theHighestPriorityCandidatesAreTheOnesKept() {
        when(settingsService.resolve(COMPANY_ID)).thenReturn(thresholds(false, 1));
        CompanyInsightEngineService service = engine(ruleReturning(
                candidate(InsightType.LOW_PERFORMING_BRANCH, "low", 10, InsightRole.PRIMARY),
                candidate(InsightType.LOW_PERFORMING_BRANCH, "high", 99, InsightRole.PRIMARY)));

        service.generateForCompany(COMPANY_ID, AS_OF);

        List<InsightCandidate> persisted = capturedPersisted();
        assertEquals(InsightRole.PRIMARY, byKey(persisted, "high").role());
        assertEquals(InsightRole.SUPPRESSED, byKey(persisted, "low").role());
    }

    @Test
    void theCapAppliesWithinEachCategoryNotAcrossThem() {
        // Two categories at a cap of one keeps two insights, not one. Capping globally would let
        // a noisy inventory day bury every performance signal.
        when(settingsService.resolve(COMPANY_ID)).thenReturn(thresholds(false, 1));
        CompanyInsightEngineService service = engine(ruleReturning(
                candidate(InsightType.LOW_PERFORMING_BRANCH, "perf", 50, InsightRole.PRIMARY),
                candidate(InsightType.COMPANY_WIDE_LOW_STOCK, "stock", 40, InsightRole.PRIMARY)));

        service.generateForCompany(COMPANY_ID, AS_OF);

        List<InsightCandidate> persisted = capturedPersisted();
        assertEquals(InsightRole.PRIMARY, byKey(persisted, "perf").role());
        assertEquals(InsightRole.PRIMARY, byKey(persisted, "stock").role());
    }

    @Test
    void aCapOfZeroStillSurfacesOneInsightPerCategory() {
        // Math.max(1, cap): a misconfigured zero would otherwise suppress everything and make the
        // whole feature silently produce nothing visible.
        when(settingsService.resolve(COMPANY_ID)).thenReturn(thresholds(false, 0));
        CompanyInsightEngineService service = engine(ruleReturning(
                candidate(InsightType.LOW_PERFORMING_BRANCH, "a", 90, InsightRole.PRIMARY),
                candidate(InsightType.LOW_PERFORMING_BRANCH, "b", 80, InsightRole.PRIMARY)));

        service.generateForCompany(COMPANY_ID, AS_OF);

        List<InsightCandidate> persisted = capturedPersisted();
        assertEquals(InsightRole.PRIMARY, byKey(persisted, "a").role());
        assertEquals(InsightRole.SUPPRESSED, byKey(persisted, "b").role());
    }

    @Test
    void theConfiguredTtlIsAppliedToEveryPersistedInsight() {
        properties.setDefaultInsightTtlDays(21);
        CompanyInsightEngineService service = engine(ruleReturning(
                candidate(InsightType.LOW_PERFORMING_BRANCH, "a", 50, InsightRole.PRIMARY)));

        service.generateForCompany(COMPANY_ID, AS_OF);

        verify(insightRepository).upsertDetected(any(), eq(21));
    }

    // ---------------------------------------------------------------------
    // AI enrichment gating
    // ---------------------------------------------------------------------

    @Test
    void enrichmentRequiresBothThePerCompanySettingAndTheGlobalSwitch() {
        // Two independent gates. Either one off means no spend, which is what makes the global
        // switch usable as an incident kill switch without touching per-company settings.
        assertNoEnrichment(thresholds(false, 5), false);
        assertNoEnrichment(thresholds(true, 5), false);
        assertNoEnrichment(thresholds(false, 5), true);
    }

    @Test
    void enrichmentRunsWhenBothGatesAreOpen() {
        when(narrativeService.globallyEnabled()).thenReturn(true);
        when(narrativeService.enrich(any())).thenReturn(Optional.of(enrichment()));
        CompanyInsightEngineService service = engine(ruleReturning(
                candidate(InsightType.LOW_PERFORMING_BRANCH, "a", 50, InsightRole.PRIMARY)));

        service.generateForCompany(COMPANY_ID, AS_OF);

        verify(narrativeService).enrich(any());
        verify(insightRepository).applyAiEnrichment(anyLong(), anyString(), anyString(), any(),
                any(), anyString(), anyString());
    }

    @Test
    void onlyPrimaryInsightsAreNarrated() {
        // Contributing and suppressed insights are not surfaced on their own, so paying to write
        // prose for them would be spend with nothing to show.
        when(narrativeService.globallyEnabled()).thenReturn(true);
        when(narrativeService.enrich(any())).thenReturn(Optional.of(enrichment()));
        CompanyInsightEngineService service = engine(ruleReturning(
                candidate(InsightType.LOW_PERFORMING_BRANCH, "primary", 90, InsightRole.PRIMARY),
                candidate(InsightType.COMPANY_WIDE_LOW_STOCK, "contributing", 80, InsightRole.CONTRIBUTING)));

        service.generateForCompany(COMPANY_ID, AS_OF);

        verify(narrativeService, times(1)).enrich(any());
    }

    @Test
    void aCandidateSuppressedByTheCapIsNoLongerEligibleForNarration() {
        // suppressed() rewrites the role to SUPPRESSED, so the cap doubles as a spend control:
        // insights hidden by default never reach the AI provider.
        when(narrativeService.globallyEnabled()).thenReturn(true);
        when(narrativeService.enrich(any())).thenReturn(Optional.of(enrichment()));
        when(settingsService.resolve(COMPANY_ID)).thenReturn(thresholds(true, 1));
        CompanyInsightEngineService service = engine(ruleReturning(
                candidate(InsightType.LOW_PERFORMING_BRANCH, "kept", 90, InsightRole.PRIMARY),
                candidate(InsightType.LOW_PERFORMING_BRANCH, "capped", 10, InsightRole.PRIMARY)));

        service.generateForCompany(COMPANY_ID, AS_OF);

        verify(narrativeService, times(1)).enrich(any());
    }

    @Test
    void theBudgetCapsHowManyInsightsAreNarratedInOneRun() {
        properties.setAiMaxInsightsPerRun(2);
        when(narrativeService.globallyEnabled()).thenReturn(true);
        when(narrativeService.enrich(any())).thenReturn(Optional.of(enrichment()));
        when(settingsService.resolve(COMPANY_ID)).thenReturn(thresholds(true, 99));
        CompanyInsightEngineService service = engine(ruleReturning(
                candidate(InsightType.LOW_PERFORMING_BRANCH, "a", 90, InsightRole.PRIMARY),
                candidate(InsightType.LOW_PERFORMING_BRANCH, "b", 80, InsightRole.PRIMARY),
                candidate(InsightType.LOW_PERFORMING_BRANCH, "c", 70, InsightRole.PRIMARY)));

        service.generateForCompany(COMPANY_ID, AS_OF);

        verify(narrativeService, times(2)).enrich(any());
    }

    @Test
    void aFailingAiProviderIsCalledOncePerCandidateBecauseTheBudgetCountsSuccesses() {
        // Recorded, not endorsed — a real cost defect.
        //
        //   if (aiEnabled && role == PRIMARY && enriched < aiBudget) {
        //       var enrichment = narrativeService.enrich(candidate);
        //       if (enrichment.isPresent()) { ...; enriched++; }
        //   }
        //
        // `enriched` counts successes, and CompanyInsightAiNarrativeService.enrich is documented to
        // swallow every failure and return empty. So when the provider is enabled but degraded —
        // timing out, rate limiting, returning malformed JSON — no call increments the counter, the
        // budget never engages, and every PRIMARY candidate triggers another attempt.
        //
        // The cap is on successful narrations, not on calls made, which is the opposite of what a
        // budget is for: spend and latency are incurred per call. It compounds with @Transactional
        // on this method — those attempts, each likely a timeout, all happen inside one open
        // database transaction.
        //
        // Counting attempts rather than successes is a one-word change: increment before the
        // isPresent() check.
        properties.setAiMaxInsightsPerRun(1);
        when(narrativeService.globallyEnabled()).thenReturn(true);
        when(narrativeService.enrich(any())).thenReturn(Optional.empty());
        when(settingsService.resolve(COMPANY_ID)).thenReturn(thresholds(true, 99));
        CompanyInsightEngineService service = engine(ruleReturning(
                candidate(InsightType.LOW_PERFORMING_BRANCH, "a", 90, InsightRole.PRIMARY),
                candidate(InsightType.LOW_PERFORMING_BRANCH, "b", 80, InsightRole.PRIMARY),
                candidate(InsightType.LOW_PERFORMING_BRANCH, "c", 70, InsightRole.PRIMARY)));

        service.generateForCompany(COMPANY_ID, AS_OF);

        // A budget of one, yet three calls — one per PRIMARY candidate.
        verify(narrativeService, times(3)).enrich(any());
        verify(insightRepository, never()).applyAiEnrichment(anyLong(), anyString(), anyString(),
                any(), any(), anyString(), anyString());
    }

    @Test
    void aFailedNarrationLeavesTheDeterministicRenderingInPlace() {
        // The insight is still persisted and still readable; only the prose is missing. That is
        // the right degradation, and it is why the swallow inside enrich() is defensible even
        // though the budget accounting around it is not.
        when(narrativeService.globallyEnabled()).thenReturn(true);
        when(narrativeService.enrich(any())).thenReturn(Optional.empty());
        CompanyInsightEngineService service = engine(ruleReturning(
                candidate(InsightType.LOW_PERFORMING_BRANCH, "a", 50, InsightRole.PRIMARY)));

        assertEquals(1, service.generateForCompany(COMPANY_ID, AS_OF));
    }

    @Test
    void theEnrichmentIsKeyedToTheInsightItNarrates() {
        // The four identifying fields have to match the row that upsertDetected just wrote, or the
        // narrative attaches to nothing.
        when(narrativeService.globallyEnabled()).thenReturn(true);
        when(narrativeService.enrich(any())).thenReturn(Optional.of(enrichment()));
        CompanyInsightEngineService service = engine(ruleReturning(
                candidate(InsightType.LOW_PERFORMING_BRANCH, "branch-5", 50, InsightRole.PRIMARY)));

        service.generateForCompany(COMPANY_ID, AS_OF);

        verify(insightRepository).applyAiEnrichment(
                eq((long) COMPANY_ID),
                eq("LOW_PERFORMING_BRANCH"),
                eq("branch-5"),
                eq(AS_OF),
                any(),
                eq("summary"),
                eq("test-model"));
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private void assertNoEnrichment(CompanyInsightThresholds thresholds, boolean globallyEnabled) {
        Mockito.reset(narrativeService, insightRepository, settingsService);
        when(settingsService.resolve(COMPANY_ID)).thenReturn(thresholds);
        when(insightRepository.upsertDetected(any(), anyInt())).thenReturn(1);
        when(narrativeService.globallyEnabled()).thenReturn(globallyEnabled);

        engine(ruleReturning(candidate(InsightType.LOW_PERFORMING_BRANCH, "a", 50, InsightRole.PRIMARY)))
                .generateForCompany(COMPANY_ID, AS_OF);

        verify(narrativeService, never()).enrich(any());
    }

    private List<InsightCandidate> capturedPersisted() {
        ArgumentCaptor<InsightCandidate> captor = ArgumentCaptor.forClass(InsightCandidate.class);
        verify(insightRepository, Mockito.atLeastOnce()).upsertDetected(captor.capture(), anyInt());
        return captor.getAllValues();
    }

    private InsightCandidate byKey(List<InsightCandidate> candidates, String insightKey) {
        return candidates.stream()
                .filter(candidate -> insightKey.equals(candidate.insightKey()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no persisted candidate with key " + insightKey));
    }

    private CompanyInsightEngineService engine(CompanyInsightRule... rules) {
        return new CompanyInsightEngineService(
                List.of(rules), settingsService, insightRepository, properties, narrativeService);
    }

    private CompanyInsightRule ruleReturning(InsightCandidate... candidates) {
        List<InsightCandidate> produced = List.of(candidates);
        return context -> new ArrayList<>(produced);
    }

    private CompanyInsightThresholds thresholds(boolean aiEnabled, int maxPerCategory) {
        CompanyInsightThresholds base = CompanyInsightThresholds.defaults(COMPANY_ID, "EGP", "Africa/Cairo");
        return new CompanyInsightThresholds(
                base.companyId(), base.lowPerformingBranchDeviationPct(), base.criticalStockCoverageDays(),
                base.lowStockMultiBranchCount(), base.deadStockNoSaleDays(), base.deadStockMinValue(),
                base.marginDropPct(), base.materialSalesDropPct(), base.noSalesAlertDelayMinutes(),
                base.minHistoryDaysForComparison(), base.newBranchGraceDays(), maxPerCategory,
                base.insightCooldownHours(), base.currencyCode(), base.timezone(), aiEnabled);
    }

    private CompanyInsightAiNarrativeService.Enrichment enrichment() {
        return new CompanyInsightAiNarrativeService.Enrichment(
                Map.of("en", Map.of("title", "t")), "summary", "test-model");
    }

    private InsightCandidate candidate(InsightType type, String insightKey, int priority, InsightRole role) {
        return new InsightCandidate(
                COMPANY_ID,
                type,
                insightKey,
                "DAY",
                AS_OF,
                AS_OF,
                Severity.WARNING,
                priority,
                role,
                null,
                "title",
                "description",
                null,
                Map.of(),
                Map.of(),
                null,
                List.of(),
                List.of(),
                null,
                null,
                null,
                Map.of(),
                "OK",
                null);
    }
}
