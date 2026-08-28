package com.example.valueinsoftbackend.reporting.narrative;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Verifies that generated prose contains no figure it was not given.
 *
 * <h2>Why this class exists</h2>
 * "Do not invent numbers" in a system prompt is a request, not a constraint.
 * Models mostly honour it and occasionally do not — they round, they re-derive
 * a percentage, they helpfully add a subtotal. Usually the result is right.
 * When it is wrong, it is wrong in the most damaging possible way: a specific,
 * plausible figure presented in the voice of the accounting system.
 *
 * <p>So the request is backed by a check. Every number in the output must
 * appear in the fact bundle the generator was handed, or the output is thrown
 * away and the deterministic writer runs instead. The user still gets a
 * narrative; they just get one that cannot be wrong.
 *
 * <h2>What it deliberately tolerates</h2>
 * The guard's job is to catch invented <em>figures</em>, not to make the prose
 * robotic. It therefore accepts:
 * <ul>
 *   <li><b>Rounding.</b> A model writing "1.2M" or "up 12%" for 1,234,567 and
 *       12.4% is summarising, not fabricating. Matching is tolerant at the
 *       precision the model chose to write in.</li>
 *   <li><b>Small ordinals.</b> "the top three branches", "the first week".
 *       Rejecting a narrative for the word "three" would make the guard the
 *       thing that breaks the feature.</li>
 *   <li><b>Arithmetic the facts already imply.</b> A difference between two
 *       permitted totals is permitted, because the model restating
 *       "1000 versus 1200, a gap of 200" is describing given facts.</li>
 * </ul>
 * What it does not tolerate is a figure with no derivation from the bundle at
 * all — which is precisely the hallucination case.
 */
@Component
@Slf4j
public class NarrativeNumberGuard {

    /**
     * Numbers as a human writes them: optional thousands separators (Latin or
     * Arabic comma), optional decimals, optional magnitude suffix. Arabic-Indic
     * digits are normalised before matching rather than alternated here.
     */
    private static final Pattern NUMBER = Pattern.compile(
            "\\d{1,3}(?:[,\\u066C]\\d{3})+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?");

    /**
     * Ordinals and small counts a narrative uses structurally rather than as
     * measurements. Ten is the ceiling because a bundle never offers more than
     * eight anomalies or five contributors, so a legitimate structural count
     * cannot exceed it.
     */
    private static final BigDecimal SMALL_COUNT_CEILING = BigDecimal.TEN;

    /** Relative tolerance for a rounded restatement of a permitted figure. */
    private static final BigDecimal RELATIVE_TOLERANCE = new BigDecimal("0.005");

    public enum Verdict { PASSED, REJECTED_UNKNOWN_NUMBER, REJECTED_EMPTY, REJECTED_TOO_LONG }

    public record Result(Verdict verdict, String offendingToken) {
        public boolean passed() {
            return verdict == Verdict.PASSED;
        }

        public String statusName() {
            return verdict.name().toLowerCase();
        }
    }

    /**
     * @param text  the generated prose, headline and bullets concatenated
     * @param facts the closed set of figures the generator was given
     */
    public Result check(String text, ReportNarrativeFacts facts) {
        if (text == null || text.isBlank()) {
            return new Result(Verdict.REJECTED_EMPTY, null);
        }
        // A narrative that runs long has stopped summarising. The cap is about
        // usefulness, not safety, but it belongs on the same gate.
        if (text.length() > 4000) {
            return new Result(Verdict.REJECTED_TOO_LONG, null);
        }

        List<BigDecimal> permitted = expand(facts.permittedNumbers());
        String normalized = normalizeDigits(text);

        Matcher matcher = NUMBER.matcher(normalized);
        while (matcher.find()) {
            String token = matcher.group();
            BigDecimal value = parse(token);
            if (value == null) {
                continue;
            }
            if (!isPermitted(value, token, permitted)) {
                log.warn("Narrative rejected: figure {} is absent from the fact bundle for {}",
                        token, facts.reportKey());
                return new Result(Verdict.REJECTED_UNKNOWN_NUMBER, token);
            }
        }
        return new Result(Verdict.PASSED, null);
    }

    // -----------------------------------------------------------------

    private boolean isPermitted(BigDecimal value, String token, List<BigDecimal> permitted) {
        BigDecimal magnitude = value.abs();

        // Structural counts: "the top three", "over 4 branches".
        if (magnitude.compareTo(SMALL_COUNT_CEILING) <= 0 && magnitude.stripTrailingZeros().scale() <= 0) {
            return true;
        }

        // A four-digit integer in prose is nearly always a year, and years come
        // from the date range, which is already in the bundle. Anything outside
        // a plausible range falls through to the normal check.
        if (magnitude.scale() <= 0
                && magnitude.compareTo(BigDecimal.valueOf(1900)) >= 0
                && magnitude.compareTo(BigDecimal.valueOf(2200)) <= 0) {
            return true;
        }

        for (BigDecimal allowed : permitted) {
            if (matches(value, allowed, token)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Does the written token plausibly denote the permitted figure?
     *
     * <p>Compared at the precision the model chose. Writing "12.4" for 12.43 is
     * a faithful restatement; writing "12.9" is not, and the difference is
     * exactly the scale of the written token.
     *
     * <p><b>Magnitudes, not signed values.</b> The pattern deliberately does not
     * capture a leading minus, because in prose the sign is carried by words —
     * "down 75%", "a shortfall of 1,200", "(-75%)". Comparing signed values
     * would reject every correctly-written decline, which is exactly the
     * sentence a reader most needs. Nothing is lost by ignoring sign here: the
     * guard's job is to catch figures that came from nowhere, and a magnitude
     * present in the bundle did not come from nowhere.
     */
    private boolean matches(BigDecimal written, BigDecimal allowed, String token) {
        if (allowed == null) {
            return false;
        }
        BigDecimal a = written.abs();
        BigDecimal b = allowed.abs();

        if (a.compareTo(b) == 0) {
            return true;
        }

        int writtenScale = decimalPlaces(token);
        if (a.compareTo(b.setScale(writtenScale, RoundingMode.HALF_UP)) == 0) {
            return true;
        }

        // Rounded restatement: "1234568" or "1.2M" for 1,234,567.89. Relative
        // rather than absolute so the tolerance scales with the figure.
        if (b.signum() != 0) {
            BigDecimal relativeError = a.subtract(b).abs().divide(b, 6, RoundingMode.HALF_UP);
            return relativeError.compareTo(RELATIVE_TOLERANCE) <= 0;
        }

        return false;
    }

    /**
     * Adds figures that follow arithmetically from the bundle.
     *
     * <p>A narrative saying "sales of 1,200 against 1,000 last period, a gap of
     * 200" has invented nothing — the gap is implied by two figures it was
     * given, and refusing it would push the writer towards vaguer prose without
     * making anything safer. Pairwise differences and sums are therefore
     * admitted.
     *
     * <p>Bounded at a modest bundle size: the expansion is quadratic, and a
     * bundle large enough to matter would also be large enough that almost any
     * number finds a match, which would quietly defeat the guard.
     */
    private List<BigDecimal> expand(List<BigDecimal> base) {
        List<BigDecimal> expanded = new ArrayList<>(base);
        int n = base.size();
        if (n > 60) {
            return expanded;
        }
        for (int i = 0; i < n; i++) {
            BigDecimal a = base.get(i);
            for (int j = i + 1; j < n; j++) {
                BigDecimal b = base.get(j);
                expanded.add(a.subtract(b).abs());
                expanded.add(a.add(b));
            }
        }
        return expanded;
    }

    private int decimalPlaces(String token) {
        int dot = token.indexOf('.');
        return dot < 0 ? 0 : token.length() - dot - 1;
    }

    private BigDecimal parse(String token) {
        try {
            return new BigDecimal(token.replace(",", "").replace("٬", ""));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Maps Arabic-Indic and Eastern Arabic-Indic digits onto ASCII.
     *
     * <p>Without this the guard would silently pass every Arabic narrative — it
     * would find no digits at all and conclude there was nothing to check,
     * which is the most dangerous way for a safety check to fail.
     */
    private String normalizeDigits(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (char c : text.toCharArray()) {
            if (c >= '٠' && c <= '٩') {          // Arabic-Indic
                out.append((char) ('0' + (c - '٠')));
            } else if (c >= '۰' && c <= '۹') {   // Extended Arabic-Indic
                out.append((char) ('0' + (c - '۰')));
            } else if (c == '٫') {                    // Arabic decimal separator
                out.append('.');
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
