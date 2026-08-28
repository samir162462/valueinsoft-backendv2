package com.example.valueinsoftbackend.reporting.export;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.reporting.engine.ReportEngineService.ReportRunCommand;
import com.example.valueinsoftbackend.reporting.engine.ReportSqlCompiler;
import com.example.valueinsoftbackend.reporting.engine.ReportSqlCompiler.CompiledReport;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportDefinition;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportField;
import com.example.valueinsoftbackend.reporting.registry.ReportRegistry;
import com.example.valueinsoftbackend.reporting.security.ReportAccessService;
import com.example.valueinsoftbackend.reporting.security.ReportAccessService.ReportScope;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Streams a full report result to CSV or XLSX.
 *
 * <h2>Why this exists separately from the viewer's CSV button</h2>
 * The browser can only export the rows it fetched — a few hundred. A user who
 * exports "Sales by Product" and gets 500 of 12,000 rows has a silently wrong
 * spreadsheet, and nothing on screen tells them. This path re-runs the query
 * with the plan's export cap and streams the whole result to the client
 * without materializing it in memory.
 *
 * <h2>Two-phase by design</h2>
 * {@link #prepare} authorizes and compiles synchronously, so a denial is a
 * clean 403 with a JSON body. {@link #write} then runs inside the streaming
 * callback, where the HTTP status and headers have already been sent and an
 * exception can only truncate the download.
 */
@Service
@Slf4j
public class ReportExportService {

    /** Rows kept in memory by the streaming workbook; the rest spill to a temp file. */
    private static final int XLSX_WINDOW = 500;

    private final ReportRegistry registry;
    private final ReportAccessService accessService;
    private final ReportSqlCompiler compiler;
    private final NamedParameterJdbcTemplate exportJdbc;
    private final ReportPdfWriter pdfWriter;
    private final int defaultExportCap;

    public ReportExportService(ReportRegistry registry,
                               ReportAccessService accessService,
                               ReportSqlCompiler compiler,
                               ReportPdfWriter pdfWriter,
                               DataSource dataSource,
                               @Value("${vls.reporting.export.default-max-rows:20000}") int defaultExportCap,
                               @Value("${vls.reporting.export.fetch-size:500}") int fetchSize) {
        this.registry = registry;
        this.accessService = accessService;
        this.compiler = compiler;
        this.pdfWriter = pdfWriter;
        this.defaultExportCap = Math.max(1, defaultExportCap);

        // A dedicated template, not the shared bean. Setting fetchSize on the
        // application-wide JdbcTemplate would change the behaviour of every
        // other query in the app — a cursor-based fetch is right for a 250k-row
        // export and wrong for a single-row lookup.
        //
        // PostgreSQL only honours fetchSize when autocommit is off, which is
        // why write() runs inside a transaction: without it the driver buffers
        // the entire result in memory and the streaming is an illusion.
        JdbcTemplate template = new JdbcTemplate(dataSource);
        template.setFetchSize(Math.max(50, fetchSize));
        this.exportJdbc = new NamedParameterJdbcTemplate(template);
    }

    public enum Format {
        CSV("text/csv; charset=UTF-8", "csv"),
        XLSX("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "xlsx"),
        PDF("application/pdf", "pdf");

        private final String contentType;
        private final String extension;

        Format(String contentType, String extension) {
            this.contentType = contentType;
            this.extension = extension;
        }

        public String contentType() {
            return contentType;
        }

        public String extension() {
            return extension;
        }

        public static Format of(String raw) {
            if (raw == null || raw.isBlank()) {
                return CSV;
            }
            try {
                return Format.valueOf(raw.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_EXPORT_FORMAT_INVALID",
                        "Unsupported export format: " + raw);
            }
        }
    }

    /**
     * Authorized, compiled, ready to stream.
     *
     * @param title          resolved document heading
     * @param subtitle       optional description line
     * @param printedFilters the filters that produced this result, printed on
     *                       the PDF. A report whose period and scope are not on
     *                       the page cannot be checked by whoever reads it later.
     */
    public record PreparedExport(ReportDefinition definition,
                                 ReportScope scope,
                                 CompiledReport compiled,
                                 String fileName,
                                 int rowCap,
                                 String title,
                                 String subtitle,
                                 Map<String, String> printedFilters,
                                 boolean rightToLeft) {
    }

    /**
     * Authorizes and compiles. Throws before a single byte is written, so a
     * denial or a bad filter is a normal error response.
     */
    public PreparedExport prepare(String authenticatedName,
                                  String reportKey,
                                  ReportRunCommand command,
                                  Format format) {
        return prepare(authenticatedName, reportKey, command, format, null, null, false);
    }

    /**
     * @param title    resolved, localized heading from the caller — the server
     *                 holds i18n keys, not translations, so the display text
     *                 comes from the client that already resolved it
     * @param rightToLeft whether the document should be laid out RTL
     */
    public PreparedExport prepare(String authenticatedName,
                                  String reportKey,
                                  ReportRunCommand command,
                                  Format format,
                                  String title,
                                  String subtitle,
                                  boolean rightToLeft) {
        ReportDefinition definition = registry.require(reportKey);

        if (!definition.supportsExport()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_EXPORT_NOT_SUPPORTED",
                    "This report cannot be exported");
        }

        ReportScope scope = accessService.authorizeRun(
                authenticatedName, definition, command.companyId(),
                command.branchIds() == null ? List.of() : command.branchIds());

        Integer planCap = scope.entitlement().intLimit("max_export_rows");
        int rowCap = planCap != null && planCap > 0 ? planCap : defaultExportCap;

        // A PDF is a document, not a data dump: 5,000 rows is already about a
        // hundred pages, and anyone who needs more wants the spreadsheet. The
        // cap is applied here rather than in the writer so the SQL LIMIT does
        // the work instead of fetching rows only to discard them.
        if (format == Format.PDF) {
            rowCap = Math.min(rowCap, ReportPdfWriter.MAX_PDF_ROWS);
        }

        LocalDate to = command.dateTo() != null ? command.dateTo() : LocalDate.now();
        LocalDate from = command.dateFrom() != null ? command.dateFrom() : to.minusDays(29);

        ReportSqlCompiler.ReportRunRequest request = new ReportSqlCompiler.ReportRunRequest(
                from,
                to,
                scope.branchIds(),
                command.groupBy(),
                command.measures(),
                command.filters() == null ? Map.of() : command.filters(),
                command.sortBy(),
                command.sortDescending(),
                // The compiler clamps to the definition's max_row_limit, which
                // exists to protect the on-screen grid. Export is a different
                // budget, so the cap is raised here and re-clamped below.
                rowCap,
                0,
                command.sourceMode());

        CompiledReport compiled = compiler.compile(definition, request, scope);

        String fileName = "%s_%s_%s.%s".formatted(
                definition.reportKey().replace('.', '-'), from, to, format.extension());

        Map<String, String> printedFilters = new LinkedHashMap<>();
        if (definition.requiresDateRange()) {
            printedFilters.put("Period", from + " → " + to);
        }
        printedFilters.put("Branches", scope.branchIds().toString());
        if (command.filters() != null) {
            command.filters().forEach((key, value) -> {
                if (value != null && !String.valueOf(value).isBlank()) {
                    printedFilters.put(key, String.valueOf(value));
                }
            });
        }

        return new PreparedExport(
                definition, scope, compiled, fileName, rowCap,
                title != null && !title.isBlank() ? title : definition.reportKey(),
                subtitle,
                printedFilters,
                rightToLeft);
    }

    /**
     * Streams the result. Runs in its own read-only transaction — the write
     * happens on the container's async thread, after the controller returned,
     * so it must open its own boundary rather than inherit one.
     */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public void write(PreparedExport prepared, Format format, OutputStream outputStream) {
        switch (format) {
            case CSV -> writeCsv(prepared, outputStream);
            case XLSX -> writeXlsx(prepared, outputStream);
            case PDF -> writePdf(prepared, outputStream);
        }
    }

    /**
     * PDF is the one format that cannot stream: the renderer needs the whole
     * table to paginate it. That is exactly why the row cap above is far lower
     * than for CSV and XLSX — the memory ceiling is bounded by policy rather
     * than by hope.
     */
    private void writePdf(PreparedExport prepared, OutputStream outputStream) {
        List<ReportField> fields = prepared.compiled().projection();
        List<List<Object>> rows = new ArrayList<>();
        streamRows(prepared, rows::add);

        boolean truncated = rows.size() >= ReportPdfWriter.MAX_PDF_ROWS;

        pdfWriter.write(
                prepared.title(),
                prepared.subtitle(),
                fields,
                rows,
                prepared.printedFilters(),
                prepared.rightToLeft(),
                truncated,
                outputStream);
    }

    // -----------------------------------------------------------------
    // CSV
    // -----------------------------------------------------------------

    private void writeCsv(PreparedExport prepared, OutputStream outputStream) {
        List<ReportField> fields = prepared.compiled().projection();

        try (Writer writer = new BufferedWriter(
                new OutputStreamWriter(outputStream, StandardCharsets.UTF_8), 32 * 1024)) {

            // UTF-8 BOM. Without it Excel on Windows opens the file as the
            // system codepage and every Arabic column renders as mojibake —
            // which is the single most common complaint about CSV exports in
            // this market.
            writer.write('﻿');

            writeCsvRow(writer, fields.stream().map(ReportField::fieldKey).toList());

            streamRows(prepared, (values) -> {
                try {
                    writeCsvRow(writer, values.stream().map(this::csvValue).toList());
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });

            writer.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void writeCsvRow(Writer writer, List<String> cells) throws IOException {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                writer.write(',');
            }
            writer.write(escapeCsv(cells.get(i)));
        }
        writer.write("\r\n");
    }

    private String csvValue(Object value) {
        if (value == null) {
            return "";
        }
        return String.valueOf(value);
    }

    private String escapeCsv(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        boolean needsQuoting = value.indexOf(',') >= 0
                || value.indexOf('"') >= 0
                || value.indexOf('\n') >= 0
                || value.indexOf('\r') >= 0
                // A leading =, +, - or @ makes Excel treat the cell as a
                // formula. Quoting alone does not stop it, so those are
                // prefixed with a single quote below.
                || startsWithFormulaTrigger(value);

        String body = startsWithFormulaTrigger(value) ? "'" + value : value;
        if (!needsQuoting) {
            return body;
        }
        return '"' + body.replace("\"", "\"\"") + '"';
    }

    private boolean startsWithFormulaTrigger(String value) {
        if (value.isEmpty()) {
            return false;
        }
        char first = value.charAt(0);
        return first == '=' || first == '+' || first == '-' || first == '@';
    }

    // -----------------------------------------------------------------
    // XLSX
    // -----------------------------------------------------------------

    private void writeXlsx(PreparedExport prepared, OutputStream outputStream) {
        List<ReportField> fields = prepared.compiled().projection();

        // SXSSF keeps only a window of rows in memory and spills the rest to
        // a temp file, so a 250k-row export does not need 250k rows of heap.
        SXSSFWorkbook workbook = new SXSSFWorkbook(XLSX_WINDOW);
        workbook.setCompressTempFiles(true);

        try {
            Sheet sheet = workbook.createSheet("Report");
            CellStyle headerStyle = headerStyle(workbook);
            CellStyle moneyStyle = numberStyle(workbook, "#,##0.00");
            CellStyle intStyle = numberStyle(workbook, "#,##0");
            CellStyle dateStyle = dateStyle(workbook);

            Row header = sheet.createRow(0);
            for (int i = 0; i < fields.size(); i++) {
                org.apache.poi.ss.usermodel.Cell cell = header.createCell(i);
                cell.setCellValue(fields.get(i).fieldKey());
                cell.setCellStyle(headerStyle);
            }
            sheet.createFreezePane(0, 1);

            int[] rowIndex = {1};
            streamRows(prepared, (values) -> {
                Row row = sheet.createRow(rowIndex[0]++);
                for (int i = 0; i < values.size(); i++) {
                    writeXlsxCell(row.createCell(i), values.get(i), fields.get(i),
                            moneyStyle, intStyle, dateStyle);
                }
            });

            workbook.write(outputStream);
            outputStream.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            try {
                // Deletes the spill files. Skipping this leaks temp files for
                // the lifetime of the JVM.
                workbook.dispose();
                workbook.close();
            } catch (IOException e) {
                log.warn("Could not dispose export workbook: {}", e.getMessage());
            }
        }
    }

    private void writeXlsxCell(org.apache.poi.ss.usermodel.Cell cell,
                               Object value,
                               ReportField field,
                               CellStyle moneyStyle,
                               CellStyle intStyle,
                               CellStyle dateStyle) {
        if (value == null) {
            cell.setBlank();
            return;
        }

        // Numbers and dates are written as typed cells, not text: an
        // accountant who cannot sum a column has not been given a
        // spreadsheet, only a picture of one.
        if (value instanceof Number number) {
            cell.setCellValue(number.doubleValue());
            cell.setCellStyle("money".equals(field.dataType()) || "decimal".equals(field.dataType())
                    ? moneyStyle : intStyle);
            return;
        }
        if (value instanceof BigDecimal decimal) {
            cell.setCellValue(decimal.doubleValue());
            cell.setCellStyle(moneyStyle);
            return;
        }
        if (value instanceof java.sql.Date sqlDate) {
            cell.setCellValue(sqlDate.toLocalDate());
            cell.setCellStyle(dateStyle);
            return;
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            cell.setCellValue(timestamp.toLocalDateTime());
            cell.setCellStyle(dateStyle);
            return;
        }
        if (value instanceof LocalDate localDate) {
            cell.setCellValue(localDate);
            cell.setCellStyle(dateStyle);
            return;
        }
        if (value instanceof LocalDateTime localDateTime) {
            cell.setCellValue(localDateTime);
            cell.setCellStyle(dateStyle);
            return;
        }
        if (value instanceof Boolean flag) {
            cell.setCellValue(flag);
            return;
        }
        cell.setCellValue(String.valueOf(value));
    }

    private CellStyle headerStyle(Workbook workbook) {
        CellStyle style = workbook.createCellStyle();
        Font font = workbook.createFont();
        font.setBold(true);
        style.setFont(font);
        return style;
    }

    private CellStyle numberStyle(Workbook workbook, String pattern) {
        CellStyle style = workbook.createCellStyle();
        style.setDataFormat(workbook.createDataFormat().getFormat(pattern));
        return style;
    }

    private CellStyle dateStyle(Workbook workbook) {
        CellStyle style = workbook.createCellStyle();
        style.setDataFormat(workbook.createDataFormat().getFormat("yyyy-mm-dd hh:mm"));
        return style;
    }

    // -----------------------------------------------------------------

    @FunctionalInterface
    private interface RowSink {
        void accept(List<Object> values);
    }

    /**
     * Walks the result with a cursor rather than loading it into a list, so
     * peak memory stays flat regardless of how many rows the export contains.
     */
    private void streamRows(PreparedExport prepared, RowSink sink) {
        List<ReportField> fields = prepared.compiled().projection();

        // Cast to RowCallbackHandler explicitly: it and ResultSetExtractor are
        // both functional interfaces over ResultSet, so a bare lambda is
        // ambiguous and will not compile.
        RowCallbackHandler handler = (ResultSet rs) -> {
            List<Object> values = new ArrayList<>(fields.size());
            for (ReportField field : fields) {
                values.add(rs.getObject(field.fieldKey()));
            }
            sink.accept(values);
        };

        exportJdbc.query(prepared.compiled().sql(), prepared.compiled().parameters(), handler);
    }
}
