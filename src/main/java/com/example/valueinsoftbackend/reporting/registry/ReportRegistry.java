package com.example.valueinsoftbackend.reporting.registry;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.FieldRole;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.PlanMode;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportDefinition;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportField;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportFilter;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportSource;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.SourceMode;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ViewMode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Loads report definitions from the Flyway-owned registry and keeps them in memory.
 *
 * <p><strong>Why a whole-catalog snapshot rather than per-key caching.</strong>
 * The catalog is small (hundreds of rows across four tables) and read on every
 * request, while it changes only on deploy. Loading it as one immutable
 * snapshot means a request never issues a metadata query, never sees a
 * half-updated definition, and the catalog endpoint is a map lookup.
 *
 * <p>The snapshot is rebuilt lazily after {@code refresh-seconds}, so a
 * migration applied to a running cluster is picked up without a restart.
 */
@Component
@Slf4j
public class ReportRegistry {

    private final JdbcTemplate jdbcTemplate;
    private final long refreshMillis;
    private final AtomicReference<Snapshot> snapshot = new AtomicReference<>(Snapshot.empty());

    public ReportRegistry(JdbcTemplate jdbcTemplate,
                          @Value("${vls.reporting.registry.refresh-seconds:300}") long refreshSeconds) {
        this.jdbcTemplate = jdbcTemplate;
        this.refreshMillis = Math.max(5L, refreshSeconds) * 1000L;
    }

    /** All active definitions, catalog order. */
    public List<ReportDefinition> all() {
        return current().ordered();
    }

    public ReportDefinition require(String reportKey) {
        ReportDefinition definition = current().byKey().get(reportKey);
        if (definition == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "REPORT_NOT_FOUND",
                    "Unknown report: " + reportKey);
        }
        if ("disabled".equals(definition.status())) {
            throw new ApiException(HttpStatus.GONE, "REPORT_DISABLED",
                    "This report is no longer available: " + reportKey);
        }
        return definition;
    }

    /** Forces a reload; used by tests and by the admin refresh endpoint. */
    public void invalidate() {
        snapshot.set(Snapshot.empty());
    }

    private Snapshot current() {
        Snapshot existing = snapshot.get();
        if (!existing.isStale(refreshMillis)) {
            return existing;
        }
        synchronized (this) {
            Snapshot rechecked = snapshot.get();
            if (!rechecked.isStale(refreshMillis)) {
                return rechecked;
            }
            Snapshot loaded = load();
            snapshot.set(loaded);
            return loaded;
        }
    }

    private Snapshot load() {
        Map<String, List<ReportField>> fields = loadFields();
        Map<String, List<ReportFilter>> filters = loadFilters();
        Map<String, Map<SourceMode, ReportSource>> sources = loadSources();

        List<ReportDefinition> definitions = jdbcTemplate.query("""
                SELECT report_key, module_id, plan_module_id, capability_key, category,
                       title_key, description_key, engine_type, data_source_mode, default_scope,
                       min_plan_mode, default_view_mode, supports_pivot, supports_chart,
                       supports_export, supports_schedule, supports_narrative, supports_forecast,
                       requires_date_range, max_range_days, default_row_limit, max_row_limit,
                       cache_ttl_seconds, reconciliation_rule_key, accuracy_note_key,
                       sort_order, status, definition_version
                  FROM public.report_definition
                 WHERE status <> 'disabled'
                 ORDER BY module_id, category, sort_order, report_key
                """, (rs, i) -> {
            String key = rs.getString("report_key");
            return new ReportDefinition(
                    key,
                    rs.getString("module_id"),
                    rs.getString("plan_module_id"),
                    rs.getString("capability_key"),
                    rs.getString("category"),
                    rs.getString("title_key"),
                    rs.getString("description_key"),
                    rs.getString("engine_type"),
                    SourceMode.of(rs.getString("data_source_mode")),
                    rs.getString("default_scope"),
                    PlanMode.of(rs.getString("min_plan_mode")),
                    ViewMode.of(rs.getString("default_view_mode")),
                    rs.getBoolean("supports_pivot"),
                    rs.getBoolean("supports_chart"),
                    rs.getBoolean("supports_export"),
                    rs.getBoolean("supports_schedule"),
                    rs.getBoolean("supports_narrative"),
                    rs.getBoolean("supports_forecast"),
                    rs.getBoolean("requires_date_range"),
                    rs.getInt("max_range_days"),
                    rs.getInt("default_row_limit"),
                    rs.getInt("max_row_limit"),
                    rs.getInt("cache_ttl_seconds"),
                    rs.getString("reconciliation_rule_key"),
                    rs.getString("accuracy_note_key"),
                    rs.getInt("sort_order"),
                    rs.getString("status"),
                    rs.getInt("definition_version"),
                    fields.getOrDefault(key, List.of()),
                    filters.getOrDefault(key, List.of()),
                    sources.getOrDefault(key, Map.of()));
        });

        Map<String, ReportDefinition> byKey = new HashMap<>();
        List<ReportDefinition> usable = new ArrayList<>();
        for (ReportDefinition definition : definitions) {
            // A definition with no source or no measurable field cannot be
            // executed. Dropping it here keeps a bad migration from surfacing
            // as a 500 on the catalog page; the drift is visible in the log.
            if (definition.sources().isEmpty()) {
                log.error("Report {} has no source row and was skipped", definition.reportKey());
                continue;
            }
            if (definition.fields().isEmpty()) {
                log.error("Report {} has no field rows and was skipped", definition.reportKey());
                continue;
            }
            byKey.put(definition.reportKey(), definition);
            usable.add(definition);
        }

        log.info("Report registry loaded {} definition(s)", usable.size());
        return new Snapshot(Map.copyOf(byKey), List.copyOf(usable), System.currentTimeMillis());
    }

    private Map<String, List<ReportField>> loadFields() {
        Map<String, List<ReportField>> byReport = new HashMap<>();
        jdbcTemplate.query("""
                SELECT report_key, field_key, field_role, label_key, sql_expression, data_type,
                       aggregation, display_format, is_default_group, is_default_measure,
                       is_default_column, is_sortable, anomaly_enabled,
                       drill_report_key, drill_filter_key, sort_order
                  FROM public.report_definition_field
                 ORDER BY report_key, sort_order, field_key
                """, rs -> {
            byReport.computeIfAbsent(rs.getString("report_key"), k -> new ArrayList<>())
                    .add(new ReportField(
                            rs.getString("field_key"),
                            FieldRole.valueOf(rs.getString("field_role").toUpperCase()),
                            rs.getString("label_key"),
                            rs.getString("sql_expression"),
                            rs.getString("data_type"),
                            rs.getString("aggregation"),
                            rs.getString("display_format"),
                            rs.getBoolean("is_default_group"),
                            rs.getBoolean("is_default_measure"),
                            rs.getBoolean("is_default_column"),
                            rs.getBoolean("is_sortable"),
                            rs.getBoolean("anomaly_enabled"),
                            rs.getString("drill_report_key"),
                            rs.getString("drill_filter_key"),
                            rs.getInt("sort_order")));
        });
        return byReport;
    }

    private Map<String, List<ReportFilter>> loadFilters() {
        Map<String, List<ReportFilter>> byReport = new HashMap<>();
        jdbcTemplate.query("""
                SELECT report_key, filter_key, label_key, widget, data_type, sql_predicate,
                       is_required, default_value, options_source, sort_order
                  FROM public.report_definition_filter
                 ORDER BY report_key, sort_order, filter_key
                """, rs -> {
            byReport.computeIfAbsent(rs.getString("report_key"), k -> new ArrayList<>())
                    .add(new ReportFilter(
                            rs.getString("filter_key"),
                            rs.getString("label_key"),
                            rs.getString("widget"),
                            rs.getString("data_type"),
                            rs.getString("sql_predicate"),
                            rs.getBoolean("is_required"),
                            rs.getString("default_value"),
                            rs.getString("options_source"),
                            rs.getInt("sort_order")));
        });
        return byReport;
    }

    private Map<String, Map<SourceMode, ReportSource>> loadSources() {
        Map<String, Map<SourceMode, ReportSource>> byReport = new HashMap<>();
        jdbcTemplate.query("""
                SELECT report_key, data_source_mode, from_sql, base_predicate,
                       date_column, branch_column, branch_allows_null,
                       scope_mode, company_column
                  FROM public.report_definition_source
                """, rs -> {
            SourceMode mode = SourceMode.of(rs.getString("data_source_mode"));
            byReport.computeIfAbsent(rs.getString("report_key"), k -> new EnumMap<>(SourceMode.class))
                    .put(mode, new ReportSource(
                            mode,
                            rs.getString("from_sql"),
                            rs.getString("base_predicate"),
                            rs.getString("date_column"),
                            rs.getString("branch_column"),
                            rs.getBoolean("branch_allows_null"),
                            rs.getString("scope_mode"),
                            rs.getString("company_column")));
        });
        return byReport;
    }

    private record Snapshot(Map<String, ReportDefinition> byKey,
                            List<ReportDefinition> ordered,
                            long loadedAtMillis) {

        static Snapshot empty() {
            return new Snapshot(Map.of(), List.of(), 0L);
        }

        boolean isStale(long ttlMillis) {
            return loadedAtMillis == 0L || System.currentTimeMillis() - loadedAtMillis > ttlMillis;
        }
    }
}
