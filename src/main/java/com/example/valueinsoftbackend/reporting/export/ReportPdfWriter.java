package com.example.valueinsoftbackend.reporting.export;

import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportField;
import com.openhtmltopdf.bidi.support.ICUBidiReorderer;
import com.openhtmltopdf.bidi.support.ICUBidiSplitter;
import com.openhtmltopdf.outputdevice.helper.BaseRendererBuilder;
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * Renders a report as a printable PDF.
 *
 * <h2>Why PDF is not just "another export format"</h2>
 * CSV and XLSX are for people who will keep working with the numbers. A PDF is
 * for a document that gets printed, signed, filed, or handed to a bank — so it
 * needs page furniture the spreadsheet formats do not: a title block, the
 * filters that produced it, page numbers, and a generated-at stamp. A report
 * without its filters printed on it is unfalsifiable; nobody looking at the
 * paper later can tell what period or branch it covered.
 *
 * <h2>Arabic</h2>
 * Three things are required together and all three are easy to miss:
 * an embedded font that has Arabic glyphs (the bundled Tajawal), the ICU BiDi
 * splitter and reorderer so mixed Arabic/Latin runs are ordered correctly, and
 * {@code dir="rtl"} on the document. Miss the font and you get boxes; miss the
 * BiDi support and the letters render unjoined and in reverse.
 */
@Component
@Slf4j
public class ReportPdfWriter {

    /** Landscape past this many columns; a portrait A4 cannot hold more legibly. */
    private static final int LANDSCAPE_THRESHOLD = 6;

    /**
     * Hard cap. A PDF is a document, not a data dump — 5,000 rows is already
     * ~100 pages, and anyone who needs more wants the spreadsheet.
     */
    static final int MAX_PDF_ROWS = 5000;

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /**
     * Separator between the filter chips in the meta line.
     *
     * <p>NOTE: openhtmltopdf parses the document as XML, not HTML. Only the
     * five predefined XML entities ({@code &lt; &gt; &amp; &quot; &apos;}) and
     * NUMERIC character references are legal — a named HTML entity such as
     * {@code &nbsp;} makes the whole render fail with
     * "The entity 'nbsp' was referenced, but not declared", and because
     * rendering happens after the response has started, the user sees a broken
     * download rather than a clean error. Hence {@code &#160;}.
     */
    private static final String SEPARATOR = " &#160;·&#160; ";

    public void write(String title,
                      String subtitle,
                      List<ReportField> fields,
                      List<List<Object>> rows,
                      Map<String, String> appliedFilters,
                      boolean rightToLeft,
                      boolean truncated,
                      OutputStream outputStream) {

        String html = buildHtml(title, subtitle, fields, rows, appliedFilters, rightToLeft, truncated);

        PdfRendererBuilder builder = new PdfRendererBuilder();
        builder.useFastMode();
        registerFont(builder, "/fonts/Tajawal-Regular.ttf", 400);
        registerFont(builder, "/fonts/Tajawal-Bold.ttf", 700);

        // Without these two, Arabic renders as unjoined letters in visual
        // rather than logical order — technically "present" and completely
        // unreadable.
        builder.useUnicodeBidiSplitter(new ICUBidiSplitter.ICUBidiSplitterFactory());
        builder.useUnicodeBidiReorderer(new ICUBidiReorderer());

        builder.withHtmlContent(html, null);
        builder.toStream(outputStream);
        try {
            builder.run();
            outputStream.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void registerFont(PdfRendererBuilder builder, String resourcePath, int weight) {
        try (InputStream stream = getClass().getResourceAsStream(resourcePath)) {
            if (stream == null) {
                log.warn("PDF font not found on classpath: {} — Arabic text may not render", resourcePath);
                return;
            }
            byte[] bytes = stream.readAllBytes();
            builder.useFont(() -> new ByteArrayInputStream(bytes), "Tajawal", weight,
                    BaseRendererBuilder.FontStyle.NORMAL, true);
        } catch (IOException e) {
            // A missing font degrades the document; it must not fail the
            // download, which would be worse than a PDF in a fallback face.
            log.warn("Could not load PDF font {}: {}", resourcePath, e.getMessage());
        }
    }

    private String buildHtml(String title,
                             String subtitle,
                             List<ReportField> fields,
                             List<List<Object>> rows,
                             Map<String, String> appliedFilters,
                             boolean rightToLeft,
                             boolean truncated) {

        String orientation = fields.size() > LANDSCAPE_THRESHOLD ? "A4 landscape" : "A4";
        String direction = rightToLeft ? "rtl" : "ltr";
        String textAlign = rightToLeft ? "right" : "left";

        StringBuilder html = new StringBuilder(8192);
        html.append("<!DOCTYPE html><html dir=\"").append(direction).append("\"><head>")
            .append("<meta charset=\"utf-8\"/><style>")
            .append("@page { size: ").append(orientation).append("; margin: 14mm 12mm 16mm 12mm;")
            // Page numbers live in the page margin box so they repeat without
            // being part of the flowed content.
            .append(" @bottom-center { content: counter(page) \" / \" counter(pages);")
            .append(" font-family: 'Tajawal', sans-serif; font-size: 8px; color: #7f8c8d; } }")
            .append("body { font-family: 'Tajawal', Arial, sans-serif; font-size: 9px; color: #17202a;")
            .append(" direction: ").append(direction).append("; text-align: ").append(textAlign).append("; }")
            .append("h1 { font-size: 16px; margin: 0 0 2px 0; }")
            .append(".subtitle { color: #566573; margin: 0 0 8px 0; font-size: 9px; }")
            .append(".meta { color: #566573; font-size: 8px; margin-bottom: 8px; }")
            .append(".warn { color: #9a6b00; font-size: 8px; margin-bottom: 8px; }")
            .append("table { width: 100%; border-collapse: collapse; }")
            .append("thead { display: table-header-group; }")  // repeat header on every page
            .append("tr { page-break-inside: avoid; }")
            .append("th { background: #1f4e78; color: #fff; padding: 4px 5px; border: 1px solid #d5d8dc;")
            .append(" font-weight: bold; font-size: 8px; text-align: ").append(textAlign).append("; }")
            .append("td { padding: 3px 5px; border: 1px solid #d5d8dc; }")
            .append("tbody tr:nth-child(even) { background: #f4f6f7; }")
            .append(".num { text-align: ").append(rightToLeft ? "left" : "right").append("; }")
            .append("</style></head><body>");

        html.append("<h1>").append(escape(title)).append("</h1>");
        if (subtitle != null && !subtitle.isBlank()) {
            html.append("<p class=\"subtitle\">").append(escape(subtitle)).append("</p>");
        }

        // The filters are part of the document, not decoration: a printed
        // report whose period and scope are unknown cannot be checked.
        html.append("<div class=\"meta\">");
        html.append(escape(STAMP.format(LocalDateTime.now())));
        for (Map.Entry<String, String> entry : appliedFilters.entrySet()) {
            html.append(SEPARATOR).append(escape(entry.getKey()))
                .append(": ").append(escape(entry.getValue()));
        }
        html.append("</div>");

        if (truncated) {
            html.append("<div class=\"warn\">")
                .append(escape("Showing the first " + MAX_PDF_ROWS
                        + " rows. Use the Excel export for the complete data."))
                .append("</div>");
        }

        html.append("<table><thead><tr>");
        for (ReportField field : fields) {
            html.append("<th>").append(escape(field.fieldKey())).append("</th>");
        }
        html.append("</tr></thead><tbody>");

        for (List<Object> row : rows) {
            html.append("<tr>");
            for (int i = 0; i < row.size(); i++) {
                boolean numeric = isNumeric(fields.get(i));
                html.append(numeric ? "<td class=\"num\">" : "<td>")
                    .append(escape(render(row.get(i))))
                    .append("</td>");
            }
            html.append("</tr>");
        }

        html.append("</tbody></table></body></html>");
        return html.toString();
    }

    private boolean isNumeric(ReportField field) {
        String type = field.dataType();
        return "money".equals(type) || "integer".equals(type)
                || "decimal".equals(type) || "percent".equals(type);
    }

    private String render(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return STAMP.format(timestamp.toLocalDateTime());
        }
        if (value instanceof java.sql.Date date) {
            return date.toLocalDate().toString();
        }
        if (value instanceof LocalDate localDate) {
            return localDate.toString();
        }
        return String.valueOf(value);
    }

    /**
     * Report data is tenant content and goes straight into an HTML document,
     * so it is escaped. Unescaped, a product name containing a tag would
     * corrupt the layout — and the renderer is a full HTML engine.
     */
    private String escape(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder escaped = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '<' -> escaped.append("&lt;");
                case '>' -> escaped.append("&gt;");
                case '&' -> escaped.append("&amp;");
                case '"' -> escaped.append("&quot;");
                case '\'' -> escaped.append("&#39;");
                default -> escaped.append(c);
            }
        }
        return escaped.toString();
    }
}
