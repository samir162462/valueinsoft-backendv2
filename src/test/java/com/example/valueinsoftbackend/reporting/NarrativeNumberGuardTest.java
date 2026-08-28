package com.example.valueinsoftbackend.reporting;

import com.example.valueinsoftbackend.reporting.narrative.NarrativeNumberGuard;
import com.example.valueinsoftbackend.reporting.narrative.ReportNarrativeFacts;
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
 * The guard is what turns "the model must not invent numbers" from a request in
 * a prompt into a property of the system.
 *
 * <p>It has two failure modes and they are not symmetric. Too strict, and it
 * rejects faithful narratives and the feature quietly degrades to templates
 * nobody notices are templates. Too loose, and a fabricated figure reaches a
 * customer wearing the authority of their accounting system. The second is far
 * worse, so the tests below spend most of their attention on it — but the
 * tolerance cases matter too, because a guard that rejects everything gets
 * switched off, and then it protects nothing.
 */
class NarrativeNumberGuardTest {

    private final NarrativeNumberGuard guard = new NarrativeNumberGuard();

    /** Sales of 1,234,567.89, up 12.4% on a prior 1,098,000. Cairo leads with 38.2%. */
    private ReportNarrativeFacts facts() {
        return new ReportNarrativeFacts(
                "sales.by_branch",
                "sales",
                LocalDate.of(2026, 3, 1),
                LocalDate.of(2026, 3, 31),
                31,
                12,
                false,
                Map.of("net_amount", new BigDecimal("1234567.89")),
                Map.of("net_amount", new BigDecimal("1098000.00")),
                Map.of("net_amount", new BigDecimal("12.4")),
                List.of(new ReportNarrativeFacts.RankedRow("Cairo",
                        new BigDecimal("471604.93"), new BigDecimal("38.2"))),
                List.of(),
                new BigDecimal("38.2"),
                List.of(),
                "matched",
                BigDecimal.ZERO,
                "net_amount",
                "branch_name",
                "EGP");
    }

    // -----------------------------------------------------------------
    // The case the guard exists for
    // -----------------------------------------------------------------

    @Test
    @DisplayName("a figure absent from the facts is rejected")
    void fabricatedFigureIsRejected() {
        // 847,000 appears nowhere in the bundle and is not derivable from it.
        // This is the realistic hallucination: a confident, plausible,
        // completely invented number.
        NarrativeNumberGuard.Result result = guard.check(
                "Sales reached 1234567.89 EGP, with Alexandria contributing 847000 EGP.",
                facts());

        assertFalse(result.passed());
        assertEquals(NarrativeNumberGuard.Verdict.REJECTED_UNKNOWN_NUMBER, result.verdict());
        assertEquals("847000", result.offendingToken());
    }

    @Test
    @DisplayName("a subtly wrong restatement is rejected, not rounded away")
    void wrongRestatementIsRejected() {
        // 12.9% instead of 12.4%. Close enough to look right in review, wrong
        // enough to matter. Tolerance is scale-based precisely so this fails
        // while an honest "12%" passes.
        NarrativeNumberGuard.Result result = guard.check("Sales are up 12.9% on the prior month.", facts());

        assertFalse(result.passed());
        assertEquals("12.9", result.offendingToken());
    }

    @Test
    @DisplayName("Arabic-Indic digits are checked, not skipped")
    void arabicDigitsAreChecked() {
        // Without digit normalisation the regex finds nothing in Arabic text
        // and the guard reports success — a safety check that passes because it
        // cannot see is the most dangerous kind of bug, so it gets its own test.
        NarrativeNumberGuard.Result clean = guard.check(
                "ارتفعت المبيعات بنسبة ١٢٫٤٪ لتصل إلى ١٢٣٤٥٦٧٫٨٩ جنيه.", facts());
        assertTrue(clean.passed(), "Faithful Arabic figures must pass");

        NarrativeNumberGuard.Result dirty = guard.check(
                "ارتفعت المبيعات لتصل إلى ٨٤٧٠٠٠ جنيه.", facts());
        assertFalse(dirty.passed(), "An invented figure in Arabic numerals must still be caught");
    }

    // -----------------------------------------------------------------
    // Tolerance — a guard that rejects everything gets switched off
    // -----------------------------------------------------------------

    @Test
    @DisplayName("exact and rounded restatements both pass")
    void faithfulRestatementsPass() {
        assertTrue(guard.check("Sales were 1234567.89 EGP.", facts()).passed(),
                "An exact figure must pass");
        assertTrue(guard.check("Sales were about 1234568 EGP.", facts()).passed(),
                "Rounding to the nearest unit is summarising, not fabricating");
        assertTrue(guard.check("Sales are up 12% on the prior period.", facts()).passed(),
                "12% for 12.4% is how a person would write it");
        assertTrue(guard.check("Cairo holds 38.2% of the total.", facts()).passed(),
                "A share taken straight from the bundle must pass");
    }

    @Test
    @DisplayName("thousands separators do not trip the parser")
    void formattedNumbersPass() {
        assertTrue(guard.check("Sales were 1,234,567.89 EGP against 1,098,000.00 last month.",
                facts()).passed());
    }

    @Test
    @DisplayName("small structural counts are allowed")
    void structuralCountsPass() {
        assertTrue(guard.check("The top 3 branches drive most of this.", facts()).passed(),
                "Rejecting the word 'three' would make the guard the thing that breaks the feature");
    }

    @Test
    @DisplayName("dates in the reporting window are allowed")
    void datesPass() {
        assertTrue(guard.check("Across the period from 2026-03-01 to 2026-03-31, sales held up.",
                facts()).passed());
    }

    @Test
    @DisplayName("a difference between two given figures is allowed")
    void impliedArithmeticPasses() {
        // 1,234,567.89 - 1,098,000.00 = 136,567.89. The model restating the gap
        // between two numbers it was handed has invented nothing, and refusing
        // it would push the writer towards vaguer prose without making anything
        // safer.
        assertTrue(guard.check(
                "Sales rose from 1098000.00 to 1234567.89, a gain of 136567.89 EGP.",
                facts()).passed());
    }

    // -----------------------------------------------------------------
    // Shape
    // -----------------------------------------------------------------

    @Test
    @DisplayName("empty and overlong output are rejected")
    void degenerateOutputIsRejected() {
        assertEquals(NarrativeNumberGuard.Verdict.REJECTED_EMPTY,
                guard.check("   ", facts()).verdict());
        assertEquals(NarrativeNumberGuard.Verdict.REJECTED_TOO_LONG,
                guard.check("word ".repeat(1000), facts()).verdict());
    }

    @Test
    @DisplayName("prose with no numbers at all passes")
    void numberlessProsePasses() {
        assertTrue(guard.check("Sales held steady and no branch stands out this period.",
                facts()).passed());
    }
}
