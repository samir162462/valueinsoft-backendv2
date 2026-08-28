package com.example.valueinsoftbackend.reporting.api;

import com.example.valueinsoftbackend.Service.security.TenantScopeGuard;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.AppliedFilters;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.CatalogEntry;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.CatalogResponse;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.FieldDescriptor;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.FilterDescriptor;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.InsightBlock;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.ResultMeta;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.ResultScope;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.RunRequest;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.RunResponse;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.SchemaResponse;
import com.example.valueinsoftbackend.reporting.engine.ReportEngineService;
import com.example.valueinsoftbackend.reporting.engine.ReportEngineService.ReportResult;
import com.example.valueinsoftbackend.reporting.engine.ReportEngineService.ReportRunCommand;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportDefinition;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportField;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportFilter;
import com.example.valueinsoftbackend.reporting.registry.ReportRegistry;
import com.example.valueinsoftbackend.reporting.security.ReportAccessService;
import com.example.valueinsoftbackend.reporting.security.ReportAccessService.PlanEntitlement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The entire reporting HTTP surface.
 *
 * <p>Three endpoints serve every report in the catalog. There is no
 * per-report controller and there will not be one: a new report is a Flyway
 * migration, and it appears here the moment the registry snapshot refreshes.
 */
@RestController
@Validated
@RequestMapping("/api/reports")
public class ReportController {

    private final ReportRegistry registry;
    private final ReportAccessService accessService;
    private final ReportEngineService engineService;

    public ReportController(ReportRegistry registry,
                            ReportAccessService accessService,
                            ReportEngineService engineService) {
        this.registry = registry;
        this.accessService = accessService;
        this.engineService = engineService;
    }

    /**
     * Reports this caller may actually run — filtered by capability AND plan,
     * so the UI never shows a card that 403s or asks for an upgrade on click.
     */
    @GetMapping("/catalog")
    public CatalogResponse catalog(Principal principal,
                                   @RequestParam(value = "companyId", required = false) @Positive Integer companyId) {
        TenantScopeGuard.ResolvedTenantScope tenant =
                accessService.requireCatalogAccess(principal.getName(), companyId);

        // One entitlement lookup per plan module rather than per report: the
        // catalog is ~155 rows over 3 modules.
        Map<String, PlanEntitlement> entitlementCache = new HashMap<>();
        List<CatalogEntry> visible = new ArrayList<>();

        for (ReportDefinition definition : registry.all()) {
            if (!accessService.canSee(principal.getName(), tenant.companyId(), definition, entitlementCache)) {
                continue;
            }
            visible.add(new CatalogEntry(
                    definition.reportKey(),
                    definition.moduleId(),
                    definition.category(),
                    definition.titleKey(),
                    definition.descriptionKey(),
                    definition.engineType(),
                    definition.defaultViewMode().name().toLowerCase(),
                    definition.supportsPivot(),
                    definition.supportsChart(),
                    definition.supportsExport(),
                    definition.supportsSchedule(),
                    definition.supportsNarrative(),
                    definition.supportsForecast(),
                    definition.accuracyNoteKey(),
                    definition.status(),
                    definition.sortOrder()));
        }

        return new CatalogResponse(tenant.companyId(), visible.size(), visible);
    }

    /**
     * Everything the viewer needs to render filters, columns and defaults.
     * Running the full authorization here (not just the catalog check) means a
     * user cannot enumerate the shape of a report they may not run.
     */
    @GetMapping("/{reportKey}/schema")
    public SchemaResponse schema(Principal principal,
                                 @PathVariable("reportKey") String reportKey,
                                 @RequestParam(value = "companyId", required = false) @Positive Integer companyId) {
        ReportDefinition definition = registry.require(reportKey);
        ReportAccessService.ReportScope scope =
                accessService.authorizeRun(principal.getName(), definition, companyId, List.of());

        List<FieldDescriptor> fields = new ArrayList<>(definition.fields().size());
        for (ReportField field : definition.fields()) {
            fields.add(new FieldDescriptor(
                    field.fieldKey(),
                    field.role().name().toLowerCase(),
                    field.labelKey(),
                    field.dataType(),
                    field.aggregation(),
                    field.displayFormat(),
                    field.defaultGroup(),
                    field.defaultMeasure(),
                    field.defaultColumn(),
                    field.sortable(),
                    field.drillReportKey(),
                    field.sortOrder()));
        }

        List<FilterDescriptor> filters = new ArrayList<>(definition.filters().size());
        for (ReportFilter filter : definition.filters()) {
            filters.add(new FilterDescriptor(
                    filter.filterKey(),
                    filter.labelKey(),
                    filter.widget(),
                    filter.dataType(),
                    filter.required(),
                    filter.defaultValue(),
                    parseOptions(filter.optionsSource()),
                    filter.sortOrder()));
        }

        return new SchemaResponse(
                definition.reportKey(),
                definition.moduleId(),
                definition.category(),
                definition.titleKey(),
                definition.descriptionKey(),
                definition.engineType(),
                definition.defaultViewMode().name().toLowerCase(),
                definition.requiresDateRange(),
                definition.maxRangeDays(),
                definition.defaultRowLimit(),
                definition.maxRowLimit(),
                definition.supportsPivot(),
                definition.supportsChart(),
                definition.supportsExport(),
                definition.accuracyNoteKey(),
                fields,
                filters,
                // Only the branches this role may actually select.
                scope.branchIds());
    }

    @PostMapping("/{reportKey}/run")
    public RunResponse run(Principal principal,
                           @PathVariable("reportKey") String reportKey,
                           @Valid @RequestBody RunRequest request) {

        ReportRunCommand command = new ReportRunCommand(
                request.companyId(),
                request.dateFrom(),
                request.dateTo(),
                request.branchIds(),
                request.groupBy(),
                request.measures(),
                request.filters(),
                request.sortBy(),
                request.descending(),
                request.limit(),
                request.offsetOrZero(),
                request.resolvedSourceMode());

        ReportResult result = engineService.run(principal.getName(), reportKey, command);

        List<FieldDescriptor> projection = new ArrayList<>(result.projection().size());
        for (ReportField field : result.projection()) {
            projection.add(new FieldDescriptor(
                    field.fieldKey(),
                    field.role().name().toLowerCase(),
                    field.labelKey(),
                    field.dataType(),
                    field.aggregation(),
                    field.displayFormat(),
                    field.defaultGroup(),
                    field.defaultMeasure(),
                    field.defaultColumn(),
                    field.sortable(),
                    field.drillReportKey(),
                    field.sortOrder()));
        }

        ResultMeta meta = new ResultMeta(
                result.columnKeys(),
                projection,
                "EGP",
                DateTimeFormatter.ISO_INSTANT.format(Instant.now()),
                result.dataFreshness() == null ? null : DateTimeFormatter.ISO_INSTANT.format(result.dataFreshness()),
                result.sourceMode().dbValue(),
                false,
                result.rows().size(),
                result.truncated(),
                result.durationMs());

        return new RunResponse(
                reportKey,
                meta,
                new ResultScope(result.scope().companyId(),
                        result.scope().branchIds(),
                        result.scope().scopeNarrowed()),
                new AppliedFilters(
                        result.dateFrom().toString(),
                        result.dateTo().toString(),
                        request.filters() == null ? Map.of() : request.filters()),
                result.rows(),
                result.totals(),
                // Phase 3 fills this in. The field exists now so the frontend
                // contract does not change when narrative ships.
                InsightBlock.notEnabled());
    }

    /**
     * Static option lists are declared as {@code enum:a,b,c} in the registry.
     * Anything else (a lookup key) is resolved by the frontend against an
     * existing domain endpoint, so the engine never runs an arbitrary query to
     * populate a dropdown.
     */
    private List<String> parseOptions(String optionsSource) {
        if (optionsSource == null || !optionsSource.startsWith("enum:")) {
            return List.of();
        }
        String body = optionsSource.substring("enum:".length());
        List<String> options = new ArrayList<>();
        for (String part : body.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                options.add(trimmed);
            }
        }
        return options;
    }
}
