package com.example.valueinsoftbackend.ai.sql;

import com.example.valueinsoftbackend.ai.config.AiProperties;
import com.example.valueinsoftbackend.ai.service.AiSecurityContext;
import com.example.valueinsoftbackend.ai.service.AiSecurityContextResolver;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.ColumnMapRowMapper;
import org.springframework.jdbc.core.ArgumentPreparedStatementSetter;
import org.springframework.jdbc.core.namedparam.NamedParameterUtils;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.ParsedSql;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;

@Service
@Slf4j
public class AiSqlExecutor {

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final AiProperties aiProperties;
    private final AiSecurityContextResolver securityContextResolver;
    private final AuthorizationService authorizationService;

    public AiSqlExecutor(NamedParameterJdbcTemplate jdbcTemplate, AiProperties aiProperties,
                         AiSecurityContextResolver securityContextResolver,
                         AuthorizationService authorizationService) {
        this.jdbcTemplate = jdbcTemplate;
        this.aiProperties = aiProperties;
        this.securityContextResolver = securityContextResolver;
        this.authorizationService = authorizationService;
    }

    public void assertAccess(AiSecurityContext context, Long branchId) {
        if (!aiProperties.isEnabled() || !aiProperties.isToolsEnabled() || !aiProperties.isSqlAgentEnabled()) {
            throw new AiSqlValidationException("AI structured reports are disabled.");
        }
        if (context == null || context.companyId() <= 0 || branchId == null || branchId <= 0
                || context.allowedBranchIds() == null || !context.allowedBranchIds().contains(branchId)) {
            throw new AiSqlValidationException("An authorized company and branch are required.");
        }
        securityContextResolver.validateBranchAccess(context, branchId);
        authorizationService.assertAuthenticatedCapability(context.username(), Math.toIntExact(context.companyId()),
                Math.toIntExact(branchId), "inventory.item.read");
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> execute(AiSqlPlan plan, AiSecurityContext context, Long branchId) {
        assertAccess(context, branchId);
        if (plan == null) throw new AiSqlValidationException("A report plan is required.");
        long companyId = context.companyId();
        String sql = AiSqlReportCompiler.compile(plan, companyId);
        long startedAt = System.nanoTime();
        MapSqlParameterSource params = new MapSqlParameterSource();
        params.addValue("branchId", Math.toIntExact(branchId));
        params.addValue("limit", plan.limit());
        ParsedSql parsedSql = NamedParameterUtils.parseSqlStatement(sql);
        String sqlToUse = NamedParameterUtils.substituteNamedParameters(parsedSql, params);
        Object[] values = NamedParameterUtils.buildValueArray(parsedSql, params, null);
        ArgumentPreparedStatementSetter setter = new ArgumentPreparedStatementSetter(values);
        int timeoutSeconds = Math.min(5, Math.max(1, aiProperties.getSqlQueryTimeoutSeconds()));
        int maxRows = Math.min(plan.limit(), Math.max(1, aiProperties.getSqlMaxRows()));
        log.info(
                "AI SQL SELECT executing companyId={} branchId={} timeoutSeconds={} maxRows={}",
                companyId,
                branchId,
                timeoutSeconds,
                maxRows
        );

        List<Map<String, Object>> rows = jdbcTemplate.getJdbcTemplate().query(connection -> {
            PreparedStatement statement = connection.prepareStatement(sqlToUse);
            statement.setQueryTimeout(timeoutSeconds);
            statement.setMaxRows(maxRows);
            setter.setValues(statement);
            return statement;
        }, new ColumnMapRowMapper());
        log.debug("AI SQL SELECT result companyId={} branchId={} rowCount={} durationMs={}",
                companyId,
                branchId,
                rows.size(),
                Math.max(0, (System.nanoTime() - startedAt) / 1_000_000L));
        return rows;
    }
}
