package com.example.valueinsoftbackend.reporting.narrative;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Writes a narrative without a language model.
 *
 * <h2>This is not a degraded mode</h2>
 * It is the floor the feature stands on. The AI path is allowed to be
 * unavailable — no API key, quota exhausted, provider down, output rejected by
 * {@link NarrativeNumberGuard} — and in every one of those cases a user who
 * pressed "explain this" still gets an explanation. A feature that works four
 * days in five teaches people not to rely on it.
 *
 * <p>It reads flatter than the model's prose. In exchange it is arithmetically
 * incapable of being wrong: every figure it prints is one it was handed, and
 * it makes no claim it cannot support from the bundle.
 *
 * <h2>On causation</h2>
 * This writer describes and never explains. "Cairo contributed 38% of the
 * total" is a fact. "Cairo led because of the promotion" is a guess, and a
 * deterministic writer has no business guessing — it has no information the
 * reader lacks. Suggesting where to look is as far as it goes.
 */
@Component
public class RuleBasedNarrativeWriter {

    public record Narrative(String headline, String body, List<String> bullets, String riskLevel) {
    }

    public Narrative write(ReportNarrativeFacts facts, String locale) {
        boolean arabic = isArabic(locale);
        return arabic ? writeArabic(facts) : writeEnglish(facts);
    }

    // -----------------------------------------------------------------
    // English
    // -----------------------------------------------------------------

    private Narrative writeEnglish(ReportNarrativeFacts facts) {
        Locale loc = Locale.ENGLISH;
        List<String> bullets = new ArrayList<>();

        BigDecimal total = facts.primaryTotal();
        BigDecimal change = facts.primaryChangePercent();

        String headline;
        if (total != null && change != null) {
            headline = "%s over %s, %s %s%% versus the previous %s".formatted(
                    money(total, facts.currencyCode(), loc),
                    days(facts.dayCount(), loc, false),
                    change.signum() >= 0 ? "up" : "down",
                    plain(change.abs(), loc),
                    days(facts.dayCount(), loc, false));
        } else if (total != null) {
            headline = "%s over %s across %s".formatted(
                    money(total, facts.currencyCode(), loc),
                    days(facts.dayCount(), loc, false),
                    rows(facts.rowCount(), loc, false));
        } else {
            headline = "%s in the selected period".formatted(rows(facts.rowCount(), loc, false));
        }

        if (facts.truncated()) {
            bullets.add("This page shows the first "
                    + rows(facts.rowCount(), loc, false)
                    + " only, so the totals and shares below describe the page rather than the whole period. "
                    + "Narrow the date range or add a filter for a complete picture.");
        }

        if (!facts.topRows().isEmpty()) {
            ReportNarrativeFacts.RankedRow first = facts.topRows().get(0);
            if (first.sharePercent() != null) {
                bullets.add("%s is the largest contributor at %s (%s%% of the total)."
                        .formatted(first.label(),
                                money(first.value(), facts.currencyCode(), loc),
                                plain(first.sharePercent(), loc)));
            } else {
                bullets.add("%s is the largest contributor at %s."
                        .formatted(first.label(), money(first.value(), facts.currencyCode(), loc)));
            }
        }

        if (facts.topConcentrationPercent() != null
                && facts.topConcentrationPercent().compareTo(BigDecimal.valueOf(70)) >= 0
                && facts.topRows().size() > 1) {
            bullets.add("The top %s account for %s%% of the total — the result is concentrated, so a change in any one of them moves the whole figure."
                    .formatted(count(facts.topRows().size(), loc),
                            plain(facts.topConcentrationPercent(), loc)));
        }

        if (!facts.bottomRows().isEmpty()) {
            ReportNarrativeFacts.RankedRow last = facts.bottomRows().get(facts.bottomRows().size() - 1);
            bullets.add("%s is the smallest at %s."
                    .formatted(last.label(), money(last.value(), facts.currencyCode(), loc)));
        }

        for (ReportNarrativeFacts.FlaggedAnomaly anomaly : facts.anomalies()) {
            bullets.add("%s on %s: %s came in at %s against a usual %s%s."
                    .formatted(
                            "critical".equals(anomaly.severity()) ? "Critical" : "Unusual",
                            anomaly.day(),
                            anomaly.branchName(),
                            money(anomaly.actual(), facts.currencyCode(), loc),
                            money(anomaly.expected(), facts.currencyCode(), loc),
                            anomaly.deviationPercent() == null
                                    ? ""
                                    : " (" + plain(anomaly.deviationPercent(), loc) + "%)"));
        }

        if ("mismatch".equalsIgnoreCase(facts.reconciliationStatus())) {
            bullets.add("These figures do not currently tie to the general ledger"
                    + (facts.reconciliationVariance() == null
                        ? "." : " — a difference of "
                            + money(facts.reconciliationVariance(), facts.currencyCode(), loc) + ".")
                    + " Treat the totals as provisional until that is resolved.");
        }

        if (bullets.isEmpty()) {
            bullets.add("Nothing in this period stands out against the preceding one.");
        }

        return new Narrative(headline, String.join(" ", bullets), bullets, riskLevel(facts));
    }

    // -----------------------------------------------------------------
    // Arabic
    // -----------------------------------------------------------------

    private Narrative writeArabic(ReportNarrativeFacts facts) {
        Locale loc = Locale.forLanguageTag("ar-EG");
        List<String> bullets = new ArrayList<>();

        BigDecimal total = facts.primaryTotal();
        BigDecimal change = facts.primaryChangePercent();

        String headline;
        if (total != null && change != null) {
            headline = "%s خلال %s، %s %s%% مقارنة بالفترة السابقة".formatted(
                    money(total, facts.currencyCode(), loc),
                    days(facts.dayCount(), loc, true),
                    change.signum() >= 0 ? "بزيادة" : "بانخفاض",
                    plain(change.abs(), loc));
        } else if (total != null) {
            headline = "%s خلال %s عبر %s".formatted(
                    money(total, facts.currencyCode(), loc),
                    days(facts.dayCount(), loc, true),
                    rows(facts.rowCount(), loc, true));
        } else {
            headline = "%s في الفترة المحددة".formatted(rows(facts.rowCount(), loc, true));
        }

        if (facts.truncated()) {
            bullets.add("هذه الصفحة تعرض أول "
                    + rows(facts.rowCount(), loc, true)
                    + " فقط، لذلك الإجماليات والنسب أدناه تخص الصفحة وليست الفترة كاملة. "
                    + "قلّل نطاق التاريخ أو أضف عامل تصفية للحصول على صورة كاملة.");
        }

        if (!facts.topRows().isEmpty()) {
            ReportNarrativeFacts.RankedRow first = facts.topRows().get(0);
            if (first.sharePercent() != null) {
                bullets.add("%s هو الأعلى مساهمة بمبلغ %s (%s%% من الإجمالي)."
                        .formatted(first.label(),
                                money(first.value(), facts.currencyCode(), loc),
                                plain(first.sharePercent(), loc)));
            } else {
                bullets.add("%s هو الأعلى مساهمة بمبلغ %s."
                        .formatted(first.label(), money(first.value(), facts.currencyCode(), loc)));
            }
        }

        if (facts.topConcentrationPercent() != null
                && facts.topConcentrationPercent().compareTo(BigDecimal.valueOf(70)) >= 0
                && facts.topRows().size() > 1) {
            bullets.add("أعلى %s تمثل %s%% من الإجمالي — النتيجة مركزة، وأي تغيّر في أحدها يحرّك الرقم كله."
                    .formatted(count(facts.topRows().size(), loc),
                            plain(facts.topConcentrationPercent(), loc)));
        }

        if (!facts.bottomRows().isEmpty()) {
            ReportNarrativeFacts.RankedRow last = facts.bottomRows().get(facts.bottomRows().size() - 1);
            bullets.add("%s هو الأقل بمبلغ %s."
                    .formatted(last.label(), money(last.value(), facts.currencyCode(), loc)));
        }

        for (ReportNarrativeFacts.FlaggedAnomaly anomaly : facts.anomalies()) {
            bullets.add("%s في %s: %s سجّل %s مقابل المعتاد %s%s."
                    .formatted(
                            "critical".equals(anomaly.severity()) ? "انحراف حرج" : "انحراف غير معتاد",
                            anomaly.day(),
                            anomaly.branchName(),
                            money(anomaly.actual(), facts.currencyCode(), loc),
                            money(anomaly.expected(), facts.currencyCode(), loc),
                            anomaly.deviationPercent() == null
                                    ? ""
                                    : " (" + plain(anomaly.deviationPercent(), loc) + "%)"));
        }

        if ("mismatch".equalsIgnoreCase(facts.reconciliationStatus())) {
            bullets.add("هذه الأرقام لا تتطابق حاليًا مع دفتر الأستاذ العام"
                    + (facts.reconciliationVariance() == null
                        ? "." : " — بفارق "
                            + money(facts.reconciliationVariance(), facts.currencyCode(), loc) + ".")
                    + " اعتبر الإجماليات مبدئية حتى يتم حل ذلك.");
        }

        if (bullets.isEmpty()) {
            bullets.add("لا يوجد ما يستدعي الانتباه في هذه الفترة مقارنة بالفترة السابقة.");
        }

        return new Narrative(headline, String.join(" ", bullets), bullets, riskLevel(facts));
    }

    // -----------------------------------------------------------------
    // Risk
    // -----------------------------------------------------------------

    /**
     * Derived from facts alone, never from prose. A ledger mismatch outranks
     * everything: if the numbers do not tie, no statement about them is safe.
     */
    String riskLevel(ReportNarrativeFacts facts) {
        if ("mismatch".equalsIgnoreCase(facts.reconciliationStatus())) {
            return "critical";
        }
        for (ReportNarrativeFacts.FlaggedAnomaly anomaly : facts.anomalies()) {
            if ("critical".equals(anomaly.severity())) {
                return "critical";
            }
        }
        if (!facts.anomalies().isEmpty()) {
            return "warning";
        }
        BigDecimal change = facts.primaryChangePercent();
        if (change != null && change.compareTo(BigDecimal.valueOf(-15)) <= 0) {
            return "warning";
        }
        if (change != null && change.compareTo(BigDecimal.ZERO) >= 0) {
            return "healthy";
        }
        return "watch";
    }

    // -----------------------------------------------------------------
    // Formatting
    // -----------------------------------------------------------------

    private String money(BigDecimal value, String currency, Locale locale) {
        if (value == null) {
            return "—";
        }
        NumberFormat format = NumberFormat.getNumberInstance(locale);
        format.setMaximumFractionDigits(2);
        format.setMinimumFractionDigits(0);
        String amount = format.format(value.setScale(2, RoundingMode.HALF_UP));
        return currency == null || currency.isBlank() ? amount : amount + " " + currency;
    }

    private String plain(BigDecimal value, Locale locale) {
        if (value == null) {
            return "—";
        }
        NumberFormat format = NumberFormat.getNumberInstance(locale);
        format.setMaximumFractionDigits(1);
        format.setMinimumFractionDigits(0);
        return format.format(value);
    }

    private String count(int value, Locale locale) {
        return NumberFormat.getIntegerInstance(locale).format(value);
    }

    private String days(int dayCount, Locale locale, boolean arabic) {
        if (!arabic) {
            return dayCount == 1 ? "1 day" : count(dayCount, locale) + " days";
        }
        // Arabic number agreement: 1 and 2 take distinct forms, 3-10 take the
        // plural, 11+ takes the singular after the numeral. Getting this wrong
        // is the tell that a translation was machine-produced.
        return switch (dayCount) {
            case 1 -> "يوم واحد";
            case 2 -> "يومين";
            default -> dayCount <= 10
                    ? count(dayCount, locale) + " أيام"
                    : count(dayCount, locale) + " يومًا";
        };
    }

    private String rows(int rowCount, Locale locale, boolean arabic) {
        if (!arabic) {
            return rowCount == 1 ? "1 row" : count(rowCount, locale) + " rows";
        }
        return switch (rowCount) {
            case 1 -> "صف واحد";
            case 2 -> "صفين";
            default -> rowCount <= 10
                    ? count(rowCount, locale) + " صفوف"
                    : count(rowCount, locale) + " صفًا";
        };
    }

    static boolean isArabic(String locale) {
        return locale != null && locale.trim().toLowerCase(Locale.ROOT).startsWith("ar");
    }
}
