package com.example.valueinsoftbackend.reporting.api;

import com.example.valueinsoftbackend.Service.security.TenantScopeGuard;
import com.example.valueinsoftbackend.Service.operations.HeavyOperationAdmissionController;
import com.example.valueinsoftbackend.Service.operations.HeavyOperationAdmissionController.Lease;
import com.example.valueinsoftbackend.Service.operations.HeavyOperationAdmissionController.Operation;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.AppliedFilters;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.CatalogEntry;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.CatalogResponse;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.FieldDescriptor;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.FilterDescriptor;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.InsightBlock;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.ReconciliationBlock;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.ResultMeta;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.ResultScope;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.RunRequest;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.RunResponse;
import com.example.valueinsoftbackend.reporting.api.ReportApiModels.SchemaResponse;
import com.example.valueinsoftbackend.reporting.engine.ReportEngineService;
import com.example.valueinsoftbackend.reporting.engine.ReportEngineService.ReportResult;
import com.example.valueinsoftbackend.reporting.engine.ReportEngineService.ReportRunCommand;
import com.example.valueinsoftbackend.reporting.export.ReportExportService;
import com.example.valueinsoftbackend.reporting.narrative.ReportNarrativeService;
import com.example.valueinsoftbackend.reporting.savedview.ReportSavedViewService;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportDefinition;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportField;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportFilter;
import com.example.valueinsoftbackend.reporting.registry.ReportRegistry;
import com.example.valueinsoftbackend.reporting.security.ReportAccessService;
import com.example.valueinsoftbackend.reporting.security.ReportAccessService.PlanEntitlement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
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
    private final ReportExportService exportService;
    private final ReportSavedViewService savedViewService;
    private final ReportNarrativeService narrativeService;
    private final HeavyOperationAdmissionController heavyOperations;

    public ReportController(ReportRegistry registry,
                            ReportAccessService accessService,
                            ReportEngineService engineService,
                            ReportExportService exportService,
                            ReportSavedViewService savedViewService,
                            ReportNarrativeService narrativeService,
                            HeavyOperationAdmissionController heavyOperations) {
        this.narrativeService = narrativeService;
        this.registry = registry;
        this.accessService = accessService;
        this.engineService = engineService;
        this.exportService = exportService;
        this.savedViewService = savedViewService;
        this.heavyOperations = heavyOperations;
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

        // A drill link is only advertised when the caller can actually open the
        // target. Otherwise the cell renders as a link and answers with a 403,
        // which reads as a broken product rather than a permission boundary.
        Map<String, PlanEntitlement> drillEntitlementCache = new HashMap<>();
        List<FieldDescriptor> fields = new ArrayList<>(definition.fields().size());
        for (ReportField field : definition.fields()) {
            boolean drillVisible = field.hasDrill()
                    && isDrillTargetVisible(principal.getName(), scope.companyId(),
                            field.drillReportKey(), drillEntitlementCache);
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
                    drillVisible ? field.drillReportKey() : null,
                    drillVisible ? field.drillFilterKey() : null,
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
                definition.supportsNarrative(),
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
                    field.hasDrill() ? field.drillReportKey() : null,
                    field.hasDrill() ? field.drillFilterKey() : null,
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
                new ReconciliationBlock(
                        result.reconciliation().statusName(),
                        result.reconciliation().ruleKey(),
                        result.reconciliation().description(),
                        result.reconciliation().reportTotal(),
                        result.reconciliation().glTotal(),
                        result.reconciliation().difference()),
                // Phase 3 fills this in. The field exists now so the frontend
                // contract does not change when narrative ships.
                InsightBlock.notEnabled());
    }

    /**
     * Streams the full result set as CSV or XLSX.
     *
     * <p>Distinct from the viewer's CSV button, which can only save the rows
     * the browser fetched. This re-runs the query up to the plan's export cap
     * and streams it, so the file is the whole report rather than the first
     * page of it.
     */
    /**
     * A plain-language reading of a report result.
     *
     * <p>Runs the report first — which is where authorization happens — then
     * applies the narrative capability on top. The response always carries
     * {@code generator}, because "a model wrote this" and "a deterministic
     * template wrote this" are different claims and the UI must be able to say
     * which one the reader is looking at.
     */
    @PostMapping("/{reportKey}/narrative")
    public NarrativeResponse narrative(Principal principal,
                                       @PathVariable("reportKey") String reportKey,
                                       @RequestParam(value = "locale", defaultValue = "en") String locale,
                                       @RequestParam(value = "currency", required = false) String currency,
                                       @RequestParam(value = "refresh", defaultValue = "false") boolean refresh,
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

        ReportNarrativeService.NarrativeResult narrative = narrativeService.generate(
                principal.getName(), principal, reportKey, command, locale, currency, refresh);

        return new NarrativeResponse(
                narrative.headline(),
                narrative.body(),
                narrative.bullets(),
                narrative.riskLevel(),
                narrative.generator(),
                narrative.guardStatus(),
                narrative.modelName(),
                narrative.cached());
    }

    /**
     * @param generator   'ai' or 'rule' — surfaced so the UI can label the
     *                    source honestly rather than implying every summary
     *                    came from a model
     * @param guardStatus anything other than 'passed' means the model's output
     *                    was discarded for containing an unverifiable figure
     */
    public record NarrativeResponse(String headline,
                                    String body,
                                    List<String> bullets,
                                    String riskLevel,
                                    String generator,
                                    String guardStatus,
                                    String modelName,
                                    boolean cached) {
    }

    @PostMapping("/{reportKey}/export")
    public ResponseEntity<StreamingResponseBody> export(
            Principal principal,
            @PathVariable("reportKey") String reportKey,
            @RequestParam(value = "format", defaultValue = "csv") String format,
            // The registry stores i18n KEYS, not translations, so the display
            // title for a PDF has to come from the client that already resolved
            // it. Falls back to the report key when absent.
            @RequestParam(value = "title", required = false) String title,
            @RequestParam(value = "subtitle", required = false) String subtitle,
            @RequestParam(value = "rtl", defaultValue = "false") boolean rightToLeft,
            @Valid @RequestBody RunRequest request) {

        ReportExportService.Format exportFormat = ReportExportService.Format.of(format);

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
                null,
                0,
                request.resolvedSourceMode());

        // Authorize and compile BEFORE returning the response entity. Once
        // streaming starts the status line is already on the wire, and a 403
        // would arrive as a corrupt download instead of an error the UI can
        // show.
        Operation operation = switch (exportFormat) {
            case CSV -> Operation.CSV;
            case XLSX -> Operation.XLSX;
            case PDF -> Operation.PDF;
        };
        Lease lease = heavyOperations.acquire(request.companyId(), operation);
        try {
            ReportExportService.PreparedExport prepared = exportService.prepare(
                    principal.getName(), reportKey, command, exportFormat,
                    title, subtitle, rightToLeft);

            StreamingResponseBody body = heavyOperations.stream(lease, outputStream ->
                    exportService.write(prepared, exportFormat, outputStream));

            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType(exportFormat.contentType()))
                    .header(HttpHeaders.CONTENT_DISPOSITION, contentDisposition(prepared.fileName()))
                    // The file is generated per request from live data; a cached
                    // copy would hand yesterday's numbers to today's question.
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .body(body);
        } catch (RuntimeException | Error failure) {
            lease.fail(0);
            throw failure;
        }
    }

    /**
     * RFC 6266 disposition with both a plain and a UTF-8 filename. Report keys
     * are ASCII today, but the fallback matters the moment a localized name is
     * used — older clients read {@code filename}, modern ones prefer
     * {@code filename*}.
     */
    private String contentDisposition(String fileName) {
        String asciiFallback = fileName.replaceAll("[^A-Za-z0-9._-]", "_");
        String encoded = URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
        return "attachment; filename=\"" + asciiFallback + "\"; filename*=UTF-8''" + encoded;
    }

    // -----------------------------------------------------------------
    // Saved views
    // -----------------------------------------------------------------

    @GetMapping("/{reportKey}/views")
    public List<ReportSavedViewService.SavedView> listViews(
            Principal principal,
            @PathVariable("reportKey") String reportKey,
            @RequestParam(value = "companyId", required = false) @Positive Integer companyId) {
        return savedViewService.list(principal.getName(), reportKey, companyId);
    }

    @PostMapping("/{reportKey}/views")
    public ReportSavedViewService.SavedView createView(
            Principal principal,
            @PathVariable("reportKey") String reportKey,
            @RequestParam(value = "companyId", required = false) @Positive Integer companyId,
            @RequestBody ReportSavedViewService.SaveViewCommand command) {
        return savedViewService.create(principal.getName(), reportKey, companyId, command);
    }

    @PutMapping("/{reportKey}/views/{savedViewId}")
    public ReportSavedViewService.SavedView updateView(
            Principal principal,
            @PathVariable("reportKey") String reportKey,
            @PathVariable("savedViewId") @Positive long savedViewId,
            @RequestParam(value = "companyId", required = false) @Positive Integer companyId,
            @RequestBody ReportSavedViewService.SaveViewCommand command) {
        return savedViewService.update(principal.getName(), reportKey, savedViewId, companyId, command);
    }

    @DeleteMapping("/{reportKey}/views/{savedViewId}")
    public ResponseEntity<Void> deleteView(
            Principal principal,
            @PathVariable("reportKey") String reportKey,
            @PathVariable("savedViewId") @Positive long savedViewId,
            @RequestParam(value = "companyId", required = false) @Positive Integer companyId) {
        savedViewService.delete(principal.getName(), reportKey, savedViewId, companyId);
        return ResponseEntity.noContent().build();
    }

    /**
     * Can this caller open the drill target?
     *
     * <p>A missing target is treated as not visible rather than an error: the
     * composite FK in V203 makes a dangling link impossible in practice, but a
     * schema request should degrade to "no link" rather than 500 if one ever
     * appears.
     */
    private boolean isDrillTargetVisible(String authenticatedName,
                                         int companyId,
                                         String targetReportKey,
                                         Map<String, PlanEntitlement> entitlementCache) {
        try {
            ReportDefinition target = registry.require(targetReportKey);
            return accessService.canSee(authenticatedName, companyId, target, entitlementCache);
        } catch (RuntimeException e) {
            return false;
        }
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
