package com.example.valueinsoftbackend.ai.sql;

import com.example.valueinsoftbackend.DatabaseRequests.*;
import com.example.valueinsoftbackend.Model.Branch;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.ai.audit.AiToolAuditService;
import com.example.valueinsoftbackend.ai.config.AiProperties;
import com.example.valueinsoftbackend.ai.service.*;
import com.google.gson.Gson;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import javax.sql.DataSource;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Same model-to-JDBC isolation contract runs on H2 locally and mandatory PostgreSQL CI. */
abstract class AiSqlReportContract {
    abstract DataSource dataSource();
    AiSqlExecutor executor;
    AiSqlAgentService agent;
    AiModelClient model;
    AiProperties properties;
    AuthorizationService authorization;
    AiSecurityContext context = new AiSecurityContext(970001, 1, "local-user", "User", 970011L, Set.of(970011L, 970012L));

    @BeforeEach void setupReports() {
        properties = new AiProperties();
        properties.setEnabled(true);
        properties.getSqlAgent().setEnabled(true);
        authorization = mock(AuthorizationService.class);
        DbBranch branches = mock(DbBranch.class);
        when(branches.getBranchById(970011)).thenReturn(new Branch(970011, 970001, "Local", "Local", null));
        when(branches.getBranchById(970012)).thenReturn(new Branch(970012, 970001, "Other", "Other", null));
        when(branches.getBranchById(970021)).thenReturn(new Branch(970021, 970002, "Foreign", "Foreign", null));
        var resolver = new AiSecurityContextResolver(mock(DbUsers.class), mock(DbCompany.class), branches);
        executor = spy(new AiSqlExecutor(new NamedParameterJdbcTemplate(dataSource()), properties, resolver, authorization));
        model = mock(AiModelClient.class);
        agent = new AiSqlAgentService(model, new AiSqlValidator(), executor, mock(AiToolAuditService.class), new Gson());
    }

    @Test void joinsReturnOnlySelectedBranchAndExplicitNonSensitiveColumns() {
        var rows = executor.execute(new AiSqlPlan(AiSqlPlan.Report.BRANCH_STOCK, 50), context, 970011L);
        assertEquals(2, rows.size());
        assertEquals("LOCAL_PRODUCT", rows.getFirst().get("product_name"));
        assertEquals(3, ((Number) rows.getFirst().get("quantity_on_hand")).intValue());
        assertEquals(Set.of("product_id", "product_name", "quantity_on_hand", "reserved_quantity"), rows.getFirst().keySet());
        assertFalse(rows.toString().contains("FOREIGN"));
        assertFalse(rows.toString().contains("PRIVATE_SECRET"));
        verify(authorization).assertAuthenticatedCapability("local-user", 970001, 970011, "inventory.item.read");
    }
    @Test void aggregationAndLowStockCannotCountAnotherBranchOrTenant() {
        var count = executor.execute(new AiSqlPlan(AiSqlPlan.Report.IN_STOCK_PRODUCT_COUNT, 20), context, 970011L);
        assertEquals(2, ((Number) count.getFirst().get("product_count")).intValue());
        var low = executor.execute(new AiSqlPlan(AiSqlPlan.Report.LOW_STOCK, 20), context, 970011L);
        assertEquals(1, low.size());
        assertEquals("LOCAL_PRODUCT", low.getFirst().get("product_name"));
        var foreign = new AiSecurityContext(970002, 2, "foreign-user", "User", 970021L, Set.of(970021L));
        var other = executor.execute(new AiSqlPlan(AiSqlPlan.Report.BRANCH_STOCK, 20), foreign, 970021L);
        assertEquals("FOREIGN_TENANT", other.getFirst().get("product_name"));
    }
    @Test void planAndConfigurationRowLimitsAreEnforced() {
        assertEquals(1, executor.execute(new AiSqlPlan(AiSqlPlan.Report.BRANCH_STOCK, 1), context, 970011L).size());
        properties.setSqlMaxRows(1);
        assertEquals(1, executor.execute(new AiSqlPlan(AiSqlPlan.Report.BRANCH_STOCK, 50), context, 970011L).size());
    }
    @Test void modelCanOnlyChooseReportAndSummaryReceivesScopedRows() {
        when(model.generate(any())).thenReturn(new AiModelResponse("{\"report\":\"BRANCH_STOCK\",\"limit\":20}", "test", false),
                new AiModelResponse("Two local products", "test", false));
        var answer = agent.answer(context, UUID.randomUUID(), 970011L, "Show stock", "");
        assertEquals(2, answer.rowCount());
        var requests = org.mockito.ArgumentCaptor.forClass(AiModelRequest.class);
        verify(model, times(2)).generate(requests.capture());
        String summary = requests.getAllValues().get(1).userMessage();
        assertTrue(summary.contains("LOCAL_PRODUCT"));
        assertFalse(summary.contains("FOREIGN_TENANT"));
        assertFalse(summary.contains("FOREIGN_BRANCH"));
        assertFalse(summary.contains("PRIVATE_SECRET"));
    }
    @Test void maliciousModelSqlNeverReachesTheExecutor() {
        when(model.generate(any())).thenReturn(new AiModelResponse("{\"sql\":\"select :branchId, * from c_970002.inventory_product\"}", "test", false));
        assertThrows(AiSqlValidationException.class, () -> agent.answer(context, UUID.randomUUID(), 970011L, "Attack", ""));
        verify(executor, never()).execute(any(), any(), any());
        verify(model, times(1)).generate(any());
    }
    @Test void rejectsMissingForeignAndForgedBranchScopesBeforeCallingModel() {
        assertThrows(AiSqlValidationException.class, () -> agent.answer(context, UUID.randomUUID(), null, "Stock", ""));
        assertThrows(AiSqlValidationException.class, () -> agent.answer(context, UUID.randomUUID(), 970021L, "Stock", ""));
        var forged = new AiSecurityContext(970001, 1, "local-user", "User", 970021L, Set.of(970021L));
        assertThrows(com.example.valueinsoftbackend.ExceptionPack.ApiException.class,
                () -> agent.answer(forged, UUID.randomUUID(), 970021L, "Stock", ""));
        verifyNoInteractions(model);
    }
    @Test void permissionDenialAndFeatureDisablePreventModelAndDatabaseExecution() {
        doThrow(new IllegalStateException("denied")).when(authorization)
                .assertAuthenticatedCapability("local-user", 970001, 970011, "inventory.item.read");
        assertThrows(IllegalStateException.class, () -> agent.answer(context, UUID.randomUUID(), 970011L, "Stock", ""));
        properties.getSqlAgent().setEnabled(false);
        assertThrows(AiSqlValidationException.class, () -> executor.execute(new AiSqlPlan(AiSqlPlan.Report.BRANCH_STOCK, 20), context, 970011L));
        verifyNoInteractions(model);
    }
    @Test void disablingReportsWhileModelRunsPreventsExecutionAndSummary() {
        when(model.generate(any())).thenAnswer(i -> {
            properties.getSqlAgent().setEnabled(false);
            return new AiModelResponse("{\"report\":\"BRANCH_STOCK\",\"limit\":20}", "test", false);
        });
        assertThrows(AiSqlValidationException.class, () -> agent.answer(context, UUID.randomUUID(), 970011L, "Stock", ""));
        verify(model, times(1)).generate(any());
    }
    @Test void permissionsAreCheckedAgainAfterTheModelReturns() {
        doNothing().doThrow(new IllegalStateException("permission revoked")).when(authorization)
                .assertAuthenticatedCapability("local-user", 970001, 970011, "inventory.item.read");
        when(model.generate(any())).thenReturn(new AiModelResponse("{\"report\":\"BRANCH_STOCK\",\"limit\":20}", "test", false));
        assertThrows(IllegalStateException.class, () -> agent.answer(context, UUID.randomUUID(), 970011L, "Stock", ""));
        verify(model, times(1)).generate(any());
        verify(authorization, times(2)).assertAuthenticatedCapability("local-user", 970001, 970011, "inventory.item.read");
    }}
