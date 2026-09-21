package com.example.valueinsoftbackend.ai.sql;

import com.example.valueinsoftbackend.ai.audit.AiToolAuditService;
import com.example.valueinsoftbackend.ai.service.AiModelClient;
import com.example.valueinsoftbackend.ai.service.AiModelRequest;
import com.example.valueinsoftbackend.ai.service.AiModelResponse;
import com.example.valueinsoftbackend.ai.service.AiSecurityContext;
import com.google.gson.Gson;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@Slf4j
public class AiSqlAgentService {

    private final AiModelClient modelClient;

    private final AiSqlValidator sqlValidator;
    private final AiSqlExecutor sqlExecutor;
    private final AiToolAuditService auditService;
    private final Gson gson;

    public AiSqlAgentService(AiModelClient modelClient,

                             AiSqlValidator sqlValidator,
                             AiSqlExecutor sqlExecutor,
                             AiToolAuditService auditService,
                             Gson gson) {
        this.modelClient = modelClient;

        this.sqlValidator = sqlValidator;
        this.sqlExecutor = sqlExecutor;
        this.auditService = auditService;
        this.gson = gson;
    }

    public AiSqlAnswer answer(AiSecurityContext context,
                              UUID conversationId,
                              Long branchId,
                              String userQuestion,
                              String conversationContext) {
        sqlExecutor.assertAccess(context, branchId);
        long startedAt = System.nanoTime();
        String generatedSql = null;
        try {
            log.debug("AI SQL agent start conversationId={} companyId={} userId={} branchId={} questionLength={} contextLength={}",
                    conversationId,
                    context.companyId(),
                    context.userId(),
                    branchId,
                    userQuestion == null ? 0 : userQuestion.length(),
                    conversationContext == null ? 0 : conversationContext.length());
            AiSqlPlan plan = planSql(context, branchId, userQuestion, conversationContext);
            generatedSql = plan.report().name();
            log.debug("AI SQL plan generated conversationId={} sqlLength={}", conversationId, generatedSql == null ? 0 : generatedSql.length());
            String validatedSql = AiSqlReportCompiler.compile(plan, context.companyId());
            log.info(
                    "AI SQL SELECT approved conversationId={} companyId={} branchId={} userId={} sqlLength={}",
                    conversationId,
                    context.companyId(),
                    branchId,
                    context.userId(),
                    validatedSql.length()
            );
            List<Map<String, Object>> rows = sqlExecutor.execute(plan, context, branchId);
            log.info(
                    "AI SQL SELECT executed conversationId={} companyId={} branchId={} rowCount={} durationMs={}",
                    conversationId,
                    context.companyId(),
                    branchId,
                    rows.size(),
                    elapsedMs(startedAt)
            );
            AiModelResponse summary = summarize(userQuestion, conversationContext, rows);
            String answer = summary.answer();
            log.debug("AI SQL summary completed conversationId={} rowCount={} answerLength={} durationMs={}",
                    conversationId,
                    rows.size(),
                    answer == null ? 0 : answer.length(),
                    elapsedMs(startedAt));
            auditService.logToolCall(
                    conversationId,
                    context.companyId(),
                    branchId,
                    context.userId(),
                    "aiSqlSelect",
                    Map.of("question", userQuestion, "sql", validatedSql),
                    "Executed read-only SELECT and returned " + rows.size() + " row(s)",
                    true,
                    null,
                    elapsedMs(startedAt)
            );
            return new AiSqlAnswer(answer, validatedSql, rows.size(), summary.providerName(), summary.providerCode());
        } catch (RuntimeException exception) {
            log.warn(
                    "AI SQL SELECT rejected conversationId={} companyId={} branchId={} userId={} sqlLength={} reason={}",
                    conversationId,
                    context.companyId(),
                    branchId,
                    context.userId(),
                    generatedSql == null ? 0 : generatedSql.length(),
                    exception.getMessage()
            );
            auditService.logToolCall(
                    conversationId,
                    context.companyId(),
                    branchId,
                    context.userId(),
                    "aiSqlSelect",
                    Map.of("question", userQuestion, "sql", generatedSql == null ? "" : generatedSql),
                    "AI SQL agent failed safely",
                    false,
                    exception.getMessage(),
                    elapsedMs(startedAt)
            );
            throw exception;
        }
    }

    private AiSqlPlan planSql(AiSecurityContext context, Long branchId, String userQuestion, String conversationContext) {
        String schemaPrompt = "Approved reports: BRANCH_STOCK (stock rows for the selected branch), "
                + "LOW_STOCK (positive quantities at most 5), IN_STOCK_PRODUCT_COUNT (distinct products with positive stock). "
                + "These reports cover inventory only. If none answers the question, return {}. Never invent a report.";
        String systemPrompt = """
                You select a server-owned inventory report for ValueInSoft.
                Return JSON only: {"report":"BRANCH_STOCK","limit":20}
                Only the report IDs listed below are accepted. Limit must be an integer from 1 to 50.
                Never return SQL, column names, filters, tenant IDs, branch IDs, joins or extra properties.
                """;
        String userPrompt = """
                User question:
                %s

                Recent conversation context:
                %s

                %s
                """.formatted(
                userQuestion,
                conversationContext == null || conversationContext.isBlank() ? "(none)" : conversationContext,
                schemaPrompt
        );

        log.debug("AI SQL plan prompt ready companyId={} branchId={} schemaPromptLength={} userPromptLength={}",
                context.companyId(),
                branchId,
                schemaPrompt.length(),
                userPrompt.length());
        AiModelResponse response = modelClient.generate(new AiModelRequest(systemPrompt, userPrompt, "SQL", ""));
        try {
            return sqlValidator.validate(response.answer());
        } catch (RuntimeException exception) {
            log.warn("AI SQL plan parse failed responseLength={}",
                    response.answer() == null ? 0 : response.answer().length());
            throw new AiSqlValidationException("The model did not return an approved report plan.");
        }
    }

    private AiModelResponse summarize(String userQuestion, String conversationContext, List<Map<String, Object>> rows) {
        String systemPrompt = """
                You answer ValueInSoft business questions from already-executed read-only SQL results.
                Do not mention SQL unless the user asks.
                If rows are empty, say no matching data was found.
                Be concise, practical, and business-focused. Include clear numbers and one next action when useful.
                """;
        String userPrompt = """
                User question:
                %s

                Recent conversation context:
                %s

                Result rows as compact JSON:
                %s
                """.formatted(
                userQuestion,
                conversationContext == null || conversationContext.isBlank() ? "(none)" : conversationContext,
                gson.toJson(rows)
        );
        log.debug("AI SQL summarize prompt ready rowCount={} userPromptLength={}", rows == null ? 0 : rows.size(), userPrompt.length());
        return modelClient.generate(new AiModelRequest(systemPrompt, userPrompt, "SQL_SUMMARY", ""));
    }

    private long elapsedMs(long startedAt) {
        return Math.max(0, (System.nanoTime() - startedAt) / 1_000_000L);
    }

    public record AiSqlAnswer(
            String answer,
            String sql,
            int rowCount,
            String providerName,
            String providerCode
    ) {
    }
}
