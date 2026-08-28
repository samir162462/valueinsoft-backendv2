package com.example.valueinsoftbackend.reporting.narrative;

import com.example.valueinsoftbackend.ai.service.AiModelClient;
import com.example.valueinsoftbackend.ai.service.AiModelRequest;
import com.example.valueinsoftbackend.ai.service.AiModelResponse;
import com.example.valueinsoftbackend.ai.service.AiPermissionService;
import com.example.valueinsoftbackend.ai.service.AiRateLimitService;
import com.example.valueinsoftbackend.ai.service.AiCostTrackingService;
import com.example.valueinsoftbackend.ai.service.AiSecurityContext;
import com.example.valueinsoftbackend.ai.service.AiSecurityContextResolver;
import com.example.valueinsoftbackend.ai.audit.AiUsageLogService;
import com.example.valueinsoftbackend.reporting.engine.ReportEngineService;
import com.example.valueinsoftbackend.reporting.engine.ReportEngineService.ReportResult;
import com.example.valueinsoftbackend.reporting.registry.ReportRegistry;
import com.example.valueinsoftbackend.reporting.security.ReportAccessService;
import com.example.valueinsoftbackend.reporting.snapshot.ReportSnapshotService;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportDefinition;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.Principal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * Turns a report result into a paragraph a manager will actually read.
 *
 * <h2>The invariant</h2>
 * Statistics detect, the language model explains. {@link ReportFactsBuilder}
 * computes every figure; the model is handed those figures and asked only to
 * decide which matter and say why; {@link NarrativeNumberGuard} then verifies
 * the output contains nothing else. If the model is unavailable, over quota, or
 * fails the guard, {@link RuleBasedNarrativeWriter} produces the answer instead.
 *
 * <p>The user therefore always gets a narrative, and never gets a wrong number.
 * Those two properties together are the whole feature; either alone is not
 * worth shipping.
 *
 * <h2>Order of operations</h2>
 * <ol>
 *   <li>run the report through the engine — this is where authorization happens</li>
 *   <li>check the narrative capability on top</li>
 *   <li>build the facts</li>
 *   <li>serve from cache if this exact question was already answered</li>
 *   <li>rate limit and cost gates, then the model</li>
 *   <li>guard, falling back to rules on any failure</li>
 *   <li>persist and cache</li>
 * </ol>
 * Deliberately not {@code @Transactional}: it calls an external API and writes
 * afterwards, and holding a database transaction open across a network call to
 * a language model is how connection pools die.
 */
@Service
@Slf4j
public class ReportNarrativeService {

    private static final String CACHE_MODE = "REPORT_NARRATIVE";

    private final ReportRegistry registry;
    private final ReportEngineService engineService;
    private final ReportAccessService accessService;
    private final ReportFactsBuilder factsBuilder;
    private final NarrativeNumberGuard guard;
    private final RuleBasedNarrativeWriter ruleWriter;
    private final ReportSnapshotService snapshotService;

    private final AiPermissionService aiPermissionService;
    private final AiRateLimitService rateLimitService;
    private final AiCostTrackingService costTrackingService;
    private final AiSecurityContextResolver securityContextResolver;
    private final AiModelClient modelClient;
    private final AiUsageLogService usageLogService;

    private final NamedParameterJdbcTemplate namedJdbc;
    private final ObjectMapper objectMapper;
    private final boolean aiEnabled;

    public ReportNarrativeService(ReportRegistry registry,
                                  ReportEngineService engineService,
                                  ReportAccessService accessService,
                                  ReportFactsBuilder factsBuilder,
                                  NarrativeNumberGuard guard,
                                  RuleBasedNarrativeWriter ruleWriter,
                                  ReportSnapshotService snapshotService,
                                  AiPermissionService aiPermissionService,
                                  AiRateLimitService rateLimitService,
                                  AiCostTrackingService costTrackingService,
                                  AiSecurityContextResolver securityContextResolver,
                                  AiModelClient modelClient,
                                  AiUsageLogService usageLogService,
                                  NamedParameterJdbcTemplate namedJdbc,
                                  ObjectMapper objectMapper,
                                  @Value("${vls.reporting.narrative.ai-enabled:true}") boolean aiEnabled) {
        this.registry = registry;
        this.engineService = engineService;
        this.accessService = accessService;
        this.factsBuilder = factsBuilder;
        this.guard = guard;
        this.ruleWriter = ruleWriter;
        this.snapshotService = snapshotService;
        this.aiPermissionService = aiPermissionService;
        this.rateLimitService = rateLimitService;
        this.costTrackingService = costTrackingService;
        this.securityContextResolver = securityContextResolver;
        this.modelClient = modelClient;
        this.usageLogService = usageLogService;
        this.namedJdbc = namedJdbc;
        this.objectMapper = objectMapper;
        this.aiEnabled = aiEnabled;
    }

    public NarrativeResult generate(String authenticatedName,
                                    Principal principal,
                                    String reportKey,
                                    ReportEngineService.ReportRunCommand command,
                                    String locale,
                                    String currencyCode,
                                    boolean forceRefresh) {

        ReportDefinition definition = registry.require(reportKey);

        // The engine authorizes. Running it first means a user without access
        // to the report is refused before anything about the narrative layer
        // is exercised.
        ReportResult result = engineService.run(authenticatedName, reportKey, command);
        accessService.assertNarrativeAccess(authenticatedName, result.scope().companyId(), definition);

        ReportNarrativeFacts facts = factsBuilder.build(result, command, authenticatedName, currencyCode);
        String normalizedLocale = normalizeLocale(locale);

        if (!facts.hasSubstance()) {
            // An empty result has no story. Saying so plainly beats a paragraph
            // of hedging about the absence of data.
            RuleBasedNarrativeWriter.Narrative empty = emptyNarrative(normalizedLocale);
            return new NarrativeResult(empty.headline(), empty.body(), empty.bullets(),
                    "healthy", "rule", "not_applicable", null, null, false, facts);
        }

        String scopeHash = snapshotService.scopeHash(result.scope());
        String filterHash = sha(String.valueOf(command.filters()) + command.groupBy() + command.measures());

        if (!forceRefresh) {
            NarrativeResult cached = findStored(result, definition, scopeHash, filterHash, normalizedLocale);
            if (cached != null) {
                return cached.asCached(facts);
            }
        }

        NarrativeResult generated = generateWithAi(principal, definition, facts, normalizedLocale);
        if (generated == null) {
            RuleBasedNarrativeWriter.Narrative rule = ruleWriter.write(facts, normalizedLocale);
            generated = new NarrativeResult(rule.headline(), rule.body(), rule.bullets(),
                    rule.riskLevel(), "rule", "not_applicable", null, null, false, facts);
        }

        store(result, definition, scopeHash, filterHash, normalizedLocale, facts, generated, authenticatedName);
        return generated;
    }

    // -----------------------------------------------------------------
    // The model path
    // -----------------------------------------------------------------

    /** @return null whenever the rule-based writer should take over. */
    private NarrativeResult generateWithAi(Principal principal,
                                           ReportDefinition definition,
                                           ReportNarrativeFacts facts,
                                           String locale) {
        if (!aiEnabled) {
            return null;
        }

        AiSecurityContext context;
        try {
            aiPermissionService.validateAiEnabled();
            context = securityContextResolver.resolve(principal);
            rateLimitService.validateDailyUserRequestLimit(context);
            costTrackingService.validateCompanyMonthlyTokenLimit(context);
        } catch (RuntimeException e) {
            // AI switched off for the tenant, daily cap reached, or monthly
            // token budget spent. All three are ordinary operating states, not
            // errors — the rule writer answers and the user is never blocked.
            log.debug("Narrative falling back to rules for {}: {}", definition.reportKey(), e.getMessage());
            return null;
        }

        long startedAt = System.nanoTime();
        AiModelResponse response;
        try {
            response = modelClient.generate(new AiModelRequest(
                    systemPrompt(),
                    userPrompt(definition, facts, locale),
                    "REPORT_NARRATIVE",
                    "",
                    "",
                    null));
        } catch (RuntimeException e) {
            log.warn("Narrative model call failed for {}: {}", definition.reportKey(), e.getMessage());
            return null;
        }

        long durationMs = Math.max(0, (System.nanoTime() - startedAt) / 1_000_000L);
        try {
            usageLogService.logChatUsage(context.companyId(), context.userId(), null, durationMs);
        } catch (RuntimeException e) {
            // Metering must not fail the request it is metering.
            log.warn("Could not record narrative AI usage: {}", e.getMessage());
        }

        if (response == null || response.answer() == null || response.answer().isBlank()) {
            return null;
        }

        Parsed parsed = parse(response.answer());
        if (parsed == null) {
            return null;
        }

        // The gate. Everything the model wrote is checked against the bundle it
        // was given; anything else and the output is discarded.
        String checkable = parsed.headline() + " " + parsed.body() + " " + String.join(" ", parsed.bullets());
        NarrativeNumberGuard.Result verdict = guard.check(checkable, facts);
        if (!verdict.passed()) {
            log.warn("Narrative for {} rejected by the number guard ({}, token={}); using rule-based writer",
                    definition.reportKey(), verdict.statusName(), verdict.offendingToken());
            RuleBasedNarrativeWriter.Narrative rule = ruleWriter.write(facts, locale);
            // Recorded as a rule narrative that carries the rejection reason,
            // so a prompt regression is visible in report_narrative rather than
            // only in the logs.
            return new NarrativeResult(rule.headline(), rule.body(), rule.bullets(),
                    rule.riskLevel(), "rule", verdict.statusName(),
                    response.modelName(), response.providerName(), false, facts);
        }

        // Risk level is derived from facts, not taken from the model. A model
        // that talks itself into "healthy" while a ledger mismatch is present
        // would turn the badge into misinformation.
        String risk = ruleWriter.riskLevel(facts);

        return new NarrativeResult(parsed.headline(), parsed.body(), parsed.bullets(),
                risk, "ai", "passed", response.modelName(), response.providerName(), false, facts);
    }

    private String systemPrompt() {
        return """
                You are ValueInSoft Reporting AI. You explain business reports to
                shop and branch managers.

                ABSOLUTE RULE: every number you write must appear verbatim in the
                facts JSON you are given. Do not calculate, do not estimate, do not
                infer a figure that is not there. If a number you want is missing,
                write the sentence without it. Your output is automatically checked
                against the facts and discarded if it contains any other number.

                Do not speculate about causes. You cannot see promotions, weather,
                staffing or competitors, so "sales fell because of the holiday" is a
                guess presented as fact. Describe what moved and say where to look.

                Return strict JSON only, with these keys:
                  headline  a single sentence, under 120 characters
                  body      two to four sentences of plain prose
                  bullets   an array of two to five short strings

                Write in the requested language. Keep it concrete and operational:
                the reader has thirty seconds and wants to know what to do next.
                """;
    }

    private String userPrompt(ReportDefinition definition, ReportNarrativeFacts facts, String locale) {
        String language = RuleBasedNarrativeWriter.isArabic(locale)
                ? "Write all user-facing text in Arabic."
                : "Write all user-facing text in English.";

        return """
                Report: %s (%s)
                %s

                Facts JSON — the only numbers you may use:
                %s
                """.formatted(
                definition.reportKey(),
                definition.category(),
                language,
                toJson(facts.asMap()));
    }

    private record Parsed(String headline, String body, List<String> bullets) {
    }

    private Parsed parse(String answer) {
        try {
            JsonNode root = objectMapper.readTree(extractJsonObject(answer));
            if (!root.isObject()) {
                return null;
            }
            String headline = text(root, "headline");
            String body = text(root, "body");
            if (headline.isBlank() && body.isBlank()) {
                return null;
            }
            List<String> bullets = new ArrayList<>();
            JsonNode bulletsNode = root.path("bullets");
            if (bulletsNode.isArray()) {
                for (JsonNode item : bulletsNode) {
                    if (item.isTextual() && !item.asText().isBlank()) {
                        bullets.add(item.asText().trim());
                    }
                }
            }
            return new Parsed(
                    headline.isBlank() ? firstSentence(body) : headline,
                    body.isBlank() ? headline : body,
                    bullets);
        } catch (Exception e) {
            log.debug("Narrative model returned unparseable output; using rule-based writer");
            return null;
        }
    }

    // -----------------------------------------------------------------
    // Persistence
    // -----------------------------------------------------------------

    private NarrativeResult findStored(ReportResult result,
                                       ReportDefinition definition,
                                       String scopeHash,
                                       String filterHash,
                                       String locale) {
        try {
            List<NarrativeResult> rows = namedJdbc.query("""
                    SELECT headline, body, bullets_json, risk_level, generator,
                           guard_status, model_name, provider_name
                      FROM public.report_narrative
                     WHERE company_id = :companyId
                       AND report_key = :reportKey
                       AND definition_version = :version
                       AND COALESCE(date_from, DATE '0001-01-01') = COALESCE(CAST(:dateFrom AS DATE), DATE '0001-01-01')
                       AND COALESCE(date_to,   DATE '0001-01-01') = COALESCE(CAST(:dateTo   AS DATE), DATE '0001-01-01')
                       AND scope_hash = :scopeHash
                       AND filter_hash = :filterHash
                       AND locale = :locale
                    """,
                    new MapSqlParameterSource()
                            .addValue("companyId", result.scope().companyId())
                            .addValue("reportKey", definition.reportKey())
                            .addValue("version", definition.definitionVersion())
                            .addValue("dateFrom", toSqlDate(result.dateFrom()))
                            .addValue("dateTo", toSqlDate(result.dateTo()))
                            .addValue("scopeHash", scopeHash)
                            .addValue("filterHash", filterHash)
                            .addValue("locale", locale),
                    (rs, i) -> new NarrativeResult(
                            rs.getString("headline"),
                            rs.getString("body"),
                            readBullets(rs.getString("bullets_json")),
                            rs.getString("risk_level"),
                            rs.getString("generator"),
                            rs.getString("guard_status"),
                            rs.getString("model_name"),
                            rs.getString("provider_name"),
                            true,
                            null));
            return rows.isEmpty() ? null : rows.get(0);
        } catch (RuntimeException e) {
            log.debug("Narrative lookup failed for {}: {}", definition.reportKey(), e.getMessage());
            return null;
        }
    }

    private void store(ReportResult result,
                       ReportDefinition definition,
                       String scopeHash,
                       String filterHash,
                       String locale,
                       ReportNarrativeFacts facts,
                       NarrativeResult narrative,
                       String authenticatedName) {
        try {
            namedJdbc.update("""
                    INSERT INTO public.report_narrative
                        (company_id, report_key, definition_version, date_from, date_to,
                         scope_hash, filter_hash, locale, facts_json, headline, body,
                         bullets_json, risk_level, generator, guard_status,
                         model_name, provider_name, generated_by)
                    VALUES
                        (:companyId, :reportKey, :version, CAST(:dateFrom AS DATE), CAST(:dateTo AS DATE),
                         :scopeHash, :filterHash, :locale, CAST(:factsJson AS JSONB), :headline, :body,
                         CAST(:bulletsJson AS JSONB), :riskLevel, :generator, :guardStatus,
                         :modelName, :providerName, :generatedBy)
                    ON CONFLICT (company_id, report_key, definition_version,
                                 COALESCE(date_from, DATE '0001-01-01'),
                                 COALESCE(date_to,   DATE '0001-01-01'),
                                 scope_hash, filter_hash, locale)
                    DO UPDATE SET
                        facts_json   = EXCLUDED.facts_json,
                        headline     = EXCLUDED.headline,
                        body         = EXCLUDED.body,
                        bullets_json = EXCLUDED.bullets_json,
                        risk_level   = EXCLUDED.risk_level,
                        generator    = EXCLUDED.generator,
                        guard_status = EXCLUDED.guard_status,
                        model_name   = EXCLUDED.model_name,
                        provider_name = EXCLUDED.provider_name,
                        generated_by = EXCLUDED.generated_by,
                        generated_at = NOW()
                    """,
                    new MapSqlParameterSource()
                            .addValue("companyId", result.scope().companyId())
                            .addValue("reportKey", definition.reportKey())
                            .addValue("version", definition.definitionVersion())
                            .addValue("dateFrom", toSqlDate(result.dateFrom()))
                            .addValue("dateTo", toSqlDate(result.dateTo()))
                            .addValue("scopeHash", scopeHash)
                            .addValue("filterHash", filterHash)
                            .addValue("locale", locale)
                            .addValue("factsJson", toJson(facts.asMap()))
                            .addValue("headline", narrative.headline())
                            .addValue("body", narrative.body())
                            .addValue("bulletsJson", toJson(narrative.bullets()))
                            .addValue("riskLevel", narrative.riskLevel())
                            .addValue("generator", narrative.generator())
                            .addValue("guardStatus", narrative.guardStatus())
                            .addValue("modelName", narrative.modelName())
                            .addValue("providerName", narrative.providerName())
                            .addValue("generatedBy", authenticatedName));
        } catch (RuntimeException e) {
            // Storage is an optimisation and an audit trail. Losing it must not
            // cost the user the narrative they are waiting for.
            log.warn("Could not store narrative for {}: {}", definition.reportKey(), e.getMessage());
        }
    }

    // -----------------------------------------------------------------

    private RuleBasedNarrativeWriter.Narrative emptyNarrative(String locale) {
        boolean arabic = RuleBasedNarrativeWriter.isArabic(locale);
        String line = arabic
                ? "لا توجد بيانات في هذه الفترة للتعليق عليها."
                : "There is no data in this period to comment on.";
        return new RuleBasedNarrativeWriter.Narrative(line, line, List.of(line), "healthy");
    }

    private List<String> readBullets(String json) {
        try {
            JsonNode node = objectMapper.readTree(json == null ? "[]" : json);
            List<String> bullets = new ArrayList<>();
            if (node.isArray()) {
                for (JsonNode item : node) {
                    if (item.isTextual()) {
                        bullets.add(item.asText());
                    }
                }
            }
            return bullets;
        } catch (Exception e) {
            return List.of();
        }
    }

    private java.sql.Date toSqlDate(LocalDate date) {
        return date == null ? null : java.sql.Date.valueOf(date);
    }

    private String normalizeLocale(String locale) {
        if (locale == null || locale.isBlank()) {
            return "en";
        }
        return RuleBasedNarrativeWriter.isArabic(locale) ? "ar" : "en";
    }

    private String text(JsonNode root, String field) {
        JsonNode node = root.path(field);
        return node.isTextual() ? node.asText().trim() : "";
    }

    private String firstSentence(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        int dot = body.indexOf('.');
        return dot > 0 ? body.substring(0, dot + 1) : body;
    }

    private String extractJsonObject(String value) {
        String candidate = value == null ? "" : value.trim();
        if (candidate.startsWith("```")) {
            candidate = candidate.replaceFirst("^```[a-zA-Z]*", "").trim();
            if (candidate.endsWith("```")) {
                candidate = candidate.substring(0, candidate.length() - 3).trim();
            }
        }
        int first = candidate.indexOf('{');
        int last = candidate.lastIndexOf('}');
        return first >= 0 && last > first ? candidate.substring(first, last + 1) : candidate;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return "{}";
        }
    }

    private String sha(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(
                    (raw == null ? "" : raw).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return String.format(Locale.ROOT, "%064x", String.valueOf(raw).hashCode());
        }
    }

    /** What the API layer returns. {@code facts} is present only on a fresh generation. */
    public record NarrativeResult(String headline,
                                  String body,
                                  List<String> bullets,
                                  String riskLevel,
                                  String generator,
                                  String guardStatus,
                                  String modelName,
                                  String providerName,
                                  boolean cached,
                                  ReportNarrativeFacts facts) {

        NarrativeResult asCached(ReportNarrativeFacts facts) {
            return new NarrativeResult(headline, body, bullets, riskLevel, generator,
                    guardStatus, modelName, providerName, true, facts);
        }
    }
}
