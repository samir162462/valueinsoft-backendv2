package com.example.valueinsoftbackend.reporting;

import com.example.valueinsoftbackend.reporting.export.ReportPdfWriter;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.FieldRole;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportField;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Renders real PDFs.
 *
 * <h2>Why this test exists</h2>
 * openhtmltopdf parses its input as <strong>XML</strong>, not HTML. That
 * single fact makes a whole class of mistakes fatal that would be harmless in
 * a browser: a named entity like {@code &nbsp;}, an unclosed {@code <br>}, a
 * stray {@code &} in tenant data. And because rendering happens inside the
 * streaming callback — after the HTTP status has been sent — the failure
 * reaches the user as a broken download rather than an error the UI can show.
 *
 * <p>So the assertion is simply: given awkward input, does a PDF come out.
 * Anything that makes the document invalid XML fails here instead of in
 * production.
 */
class ReportPdfWriterTest {

    private final ReportPdfWriter writer = new ReportPdfWriter();

    private ReportField field(String key, String dataType) {
        return new ReportField(key, FieldRole.DIMENSION, "label." + key, key, dataType,
                null, null, true, false, true, true, false, null, null, 10);
    }

    private ReportField measure(String key) {
        return new ReportField(key, FieldRole.MEASURE, "label." + key, key, "money",
                "sum", "money", false, true, true, true, false, null, null, 20);
    }

    private byte[] render(List<ReportField> fields,
                          List<List<Object>> rows,
                          Map<String, String> filters,
                          boolean rtl) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writer.write("Report", "Subtitle", fields, rows, filters, rtl, false, out);
        return out.toByteArray();
    }

    /** A PDF always starts with the %PDF- magic bytes. */
    private void assertIsPdf(byte[] bytes) {
        assertTrue(bytes.length > 500, "PDF looks empty: " + bytes.length + " bytes");
        assertEquals("%PDF", new String(bytes, 0, 4, java.nio.charset.StandardCharsets.US_ASCII));
    }

    @Test
    @DisplayName("renders a basic report")
    void rendersBasicReport() {
        byte[] pdf = render(
                List.of(field("movement_type", "text"), measure("total_amount")),
                List.of(List.of("CASH_SALE", new BigDecimal("1234.56"))),
                Map.of("Period", "2026-07-01 → 2026-07-31"),
                false);
        assertIsPdf(pdf);
    }

    @Test
    @DisplayName("renders Arabic content right-to-left")
    void rendersArabicRtl() {
        Map<String, String> filters = new LinkedHashMap<>();
        filters.put("الفترة", "2026-07-01 → 2026-07-31");
        filters.put("الفرع", "[1074]");

        byte[] pdf = render(
                List.of(field("movement_type", "text"), measure("total_amount")),
                List.of(
                        List.of("مبيعات نقدية", new BigDecimal("15000.00")),
                        List.of("مصروفات نثرية", new BigDecimal("-250.75"))),
                filters,
                true);
        assertIsPdf(pdf);
    }

    @Test
    @DisplayName("the meta separator does not use a named HTML entity")
    void metaSeparatorSurvivesXmlParsing() {
        // This is the exact regression: `&nbsp;` in the filter separator made
        // every PDF with at least one filter fail to render. Passing filters
        // is what exercises the separator at all.
        Map<String, String> filters = new LinkedHashMap<>();
        filters.put("Period", "2026-07-01 → 2026-07-31");
        filters.put("Branches", "[1, 2, 3]");
        filters.put("movement_type", "CASH_SALE");

        assertDoesNotThrow(() -> {
            byte[] pdf = render(
                    List.of(field("movement_type", "text")),
                    List.of(List.of("CASH_SALE")),
                    filters,
                    false);
            assertIsPdf(pdf);
        });
    }

    @Test
    @DisplayName("tenant data containing markup and ampersands cannot break the document")
    void escapesHostileCellContent() {
        // Product names are tenant content and go straight into an XML
        // document. An unescaped & or < is not a security problem here so much
        // as a total render failure.
        byte[] pdf = render(
                List.of(field("product_name", "text"), measure("net_amount")),
                List.of(
                        List.of("Widget & Co <b>bold</b>", new BigDecimal("10.00")),
                        List.of("5\" screen 'special' منتج", new BigDecimal("20.00")),
                        List.of("A < B > C & D", new BigDecimal("30.00"))),
                Map.of("Note", "a & b < c"),
                false);
        assertIsPdf(pdf);
    }

    @Test
    @DisplayName("null cells and an empty result still produce a valid document")
    void handlesNullsAndEmptyResults() {
        assertIsPdf(render(
                List.of(field("product_name", "text"), measure("net_amount")),
                List.of(java.util.Arrays.asList(null, null)),
                Map.of(),
                false));

        assertIsPdf(render(
                List.of(field("product_name", "text")),
                List.of(),
                Map.of(),
                false));
    }

    @Test
    @DisplayName("a wide report switches to landscape rather than clipping")
    void wideReportRenders() {
        List<ReportField> fields = List.of(
                field("a", "text"), field("b", "text"), field("c", "text"),
                field("d", "text"), field("e", "text"), field("f", "text"),
                field("g", "text"), measure("h"));

        assertIsPdf(render(
                fields,
                List.of(List.of("1", "2", "3", "4", "5", "6", "7", new BigDecimal("8"))),
                Map.of(),
                false));
    }
}
