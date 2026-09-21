package com.example.valueinsoftbackend.reporting.narrative;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rule-based writer is the floor the whole narrative feature stands on: it
 * answers whenever the model cannot. So the property that matters most is not
 * elegance, it is that it <em>always</em> produces something usable — including
 * for the awkward inputs (no comparison, no ranking, empty period) where a
 * template is most likely to emit a half-finished sentence.
 *
 * <p>This class lives in the same package as the writer on purpose:
 * {@code riskLevel} is package-private, and risk is derived from facts alone
 * rather than from the prose, so it is worth asserting directly rather than
 * inferring it from a rendered {@code Narrative}.
 */
class RuleBasedNarrativeWriterEdgeCasesTest {

    private final RuleBasedNarrativeWriter writer = new RuleBasedNarrativeWriter();
    private final NarrativeNumberGuard guard = new NarrativeNumberGuard();

    private ReportNarrativeFacts facts(Map<String, BigDecimal> totals,
                                       Map<String, BigDecimal> prior,
                                       Map<String, BigDecimal> change,
                                       List<ReportNarrativeFacts.RankedRow> top,
                                       List<ReportNarrativeFacts.FlaggedAnomaly> anomalies,
                                       String reconciliation,
                                       boolean truncated) {
        return new ReportNarrativeFacts(
                "sales.by_branch", "sales",
                LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 14),
                14, top.size(), truncated,
                totals, prior, change,
                top, List.of(), null,
                anomalies, reconciliation, reconciliation == null ? null : BigDecimal.ZERO,
                "net_amount", "branch_name", "EGP");
    }

    private ReportNarrativeFacts healthyFacts() {
        return facts(
                Map.of("net_amount", new BigDecimal("500000.00")),
                Map.of("net_amount", new BigDecimal("450000.00")),
                Map.of("net_amount", new BigDecimal("11.1")),
                List.of(new ReportNarrativeFacts.RankedRow("Cairo",
                        new BigDecimal("250000.00"), new BigDecimal("50.0"))),
                List.of(), "matched", false);
    }

    // -----------------------------------------------------------------

    @Test
    @DisplayName("produces a complete narrative in English and Arabic")
    void writesBothLanguages() {
        for (String locale : new String[]{"en", "ar"}) {
            RuleBasedNarrativeWriter.Narrative n = writer.write(healthyFacts(), locale);

            assertFalse(n.headline().isBlank(), locale + ": headline must not be empty");
            assertFalse(n.body().isBlank(), locale + ": body must not be empty");
            assertFalse(n.bullets().isEmpty(), locale + ": there must always be at least one bullet");
            assertFalse(n.headline().contains("null"),
                    locale + ": a null leaking into prose is the classic template bug");
            assertFalse(n.body().contains("null"), locale + ": no nulls in the body");
            assertFalse(n.body().contains("%s"), locale + ": no unfilled placeholders");
        }
    }

    @Test
    @DisplayName("Arabic output is actually Arabic, not English with an Arabic label")
    void arabicIsTranslated() {
        RuleBasedNarrativeWriter.Narrative n = writer.write(healthyFacts(), "ar");
        assertTrue(n.headline().codePoints().anyMatch(c -> c >= 0x0600 && c <= 0x06FF),
                "The Arabic headline must contain Arabic script");
        assertFalse(n.headline().contains("versus"), "No English left in the Arabic path");
        assertFalse(n.body().contains("contributor"), "No English left in the Arabic body");
    }

    @Test
    @DisplayName("Arabic day counts use the right number agreement")
    void arabicNumberAgreement() {
        // 1, 2, 3-10 and 11+ take four different forms in Arabic. Getting this
        // wrong is the specific tell that a translation was machine-produced,
        // and it is the first thing an Arabic-speaking customer notices.
        assertTrue(oneDay(1).contains("يوم واحد"), "1 day");
        assertTrue(oneDay(2).contains("يومين"), "2 days uses the dual");
        assertTrue(oneDay(5).contains("أيام"), "3-10 takes the plural");
        assertTrue(oneDay(14).contains("يومًا"), "11+ takes the singular accusative");
    }

    private String oneDay(int dayCount) {
        ReportNarrativeFacts f = new ReportNarrativeFacts(
                "sales.by_branch", "sales",
                LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 1).plusDays(dayCount - 1L),
                dayCount, 1, false,
                Map.of("net_amount", new BigDecimal("100.00")),
                Map.of(), Map.of(), List.of(), List.of(), null,
                List.of(), null, null, "net_amount", "branch_name", "EGP");
        return writer.write(f, "ar").headline();
    }

    // -----------------------------------------------------------------
    // The awkward inputs
    // -----------------------------------------------------------------

    @Test
    @DisplayName("survives having nothing to compare against")
    void handlesMissingComparison() {
        ReportNarrativeFacts bare = facts(
                Map.of("net_amount", new BigDecimal("500000.00")),
                Map.of(), Map.of(), List.of(), List.of(), null, false);

        for (String locale : new String[]{"en", "ar"}) {
            RuleBasedNarrativeWriter.Narrative n = writer.write(bare, locale);
            assertFalse(n.headline().isBlank());
            assertFalse(n.bullets().isEmpty(),
                    "Even with no comparison and no ranking there must be a sentence");
        }
    }

    @Test
    @DisplayName("says so plainly when nothing stands out")
    void handlesUneventfulPeriod() {
        RuleBasedNarrativeWriter.Narrative n = writer.write(
                facts(Map.of("net_amount", new BigDecimal("1.00")),
                        Map.of(), Map.of(), List.of(), List.of(), null, false),
                "en");
        assertTrue(n.bullets().get(0).toLowerCase().contains("nothing"),
                "An uneventful period should be described as one, not padded");
    }

    @Test
    @DisplayName("warns that a truncated page's totals describe the page")
    void flagsTruncation() {
        RuleBasedNarrativeWriter.Narrative n = writer.write(
                facts(Map.of("net_amount", new BigDecimal("500000.00")),
                        Map.of(), Map.of(), List.of(), List.of(), null, true),
                "en");
        assertTrue(n.bullets().get(0).contains("first"),
                "Truncation must be the first thing said — every figure below it is partial");
    }

    // -----------------------------------------------------------------
    // Risk
    // -----------------------------------------------------------------

    @Test
    @DisplayName("a ledger mismatch outranks everything else")
    void ledgerMismatchIsCritical() {
        ReportNarrativeFacts growing = facts(
                Map.of("net_amount", new BigDecimal("500000.00")),
                Map.of("net_amount", new BigDecimal("100000.00")),
                Map.of("net_amount", new BigDecimal("400.0")),
                List.of(), List.of(), "mismatch", false);

        // Sales quadrupled, which in isolation reads as healthy. It is not: if
        // the figures do not tie to the ledger, no statement about them is safe.
        assertEquals("critical", writer.riskLevel(growing));
    }

    @Test
    @DisplayName("risk tracks the facts")
    void riskLevels() {
        assertEquals("healthy", writer.riskLevel(healthyFacts()));

        assertEquals("warning", writer.riskLevel(facts(
                Map.of("net_amount", new BigDecimal("80000.00")),
                Map.of("net_amount", new BigDecimal("100000.00")),
                Map.of("net_amount", new BigDecimal("-20.0")),
                List.of(), List.of(), "matched", false)));

        assertEquals("critical", writer.riskLevel(facts(
                Map.of("net_amount", new BigDecimal("500000.00")),
                Map.of(), Map.of(), List.of(),
                List.of(new ReportNarrativeFacts.FlaggedAnomaly(
                        LocalDate.of(2026, 3, 5), "Cairo", "net_sales",
                        new BigDecimal("100"), new BigDecimal("1000"),
                        new BigDecimal("-90.0"), "below", "critical")),
                "matched", false)));
    }

    // -----------------------------------------------------------------
    // The property that ties the two halves together
    // -----------------------------------------------------------------

    @Test
    @DisplayName("its own output always survives the number guard")
    void ownOutputPassesTheGuard() {
        // The fallback is what runs when the model's output is rejected. If the
        // fallback could not itself pass the guard, the guard would be
        // asserting a standard the system cannot meet — and the inconsistency
        // would only show up as confusing prose in production.
        List<ReportNarrativeFacts> cases = List.of(
                healthyFacts(),
                facts(Map.of("net_amount", new BigDecimal("500000.00")),
                        Map.of(), Map.of(),
                        List.of(new ReportNarrativeFacts.RankedRow("Cairo",
                                new BigDecimal("500000.00"), new BigDecimal("100.0"))),
                        List.of(), "mismatch", true),
                facts(Map.of("net_amount", new BigDecimal("123456.78")),
                        Map.of("net_amount", new BigDecimal("98765.43")),
                        Map.of("net_amount", new BigDecimal("25.0")),
                        List.of(new ReportNarrativeFacts.RankedRow("Giza",
                                new BigDecimal("61728.39"), new BigDecimal("50.0"))),
                        List.of(new ReportNarrativeFacts.FlaggedAnomaly(
                                LocalDate.of(2026, 3, 9), "Giza", "net_sales",
                                new BigDecimal("1200.00"), new BigDecimal("4800.00"),
                                new BigDecimal("-75.0"), "below", "warning")),
                        "matched", false));

        for (ReportNarrativeFacts f : cases) {
            for (String locale : new String[]{"en", "ar"}) {
                RuleBasedNarrativeWriter.Narrative n = writer.write(f, locale);
                String text = n.headline() + " " + n.body();
                NarrativeNumberGuard.Result verdict = guard.check(text, f);
                assertTrue(verdict.passed(),
                        "Rule-based " + locale + " output must pass its own guard, but "
                                + verdict.statusName() + " on token '" + verdict.offendingToken()
                                + "' in: " + text);
            }
        }
    }
}

