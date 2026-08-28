package com.example.valueinsoftbackend.DatabaseRequests;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Repository
public class DbBranchOnboarding {

    public record ReadinessSnapshot(
            String branchName,
            boolean branchStorageReady,
            boolean categoriesReady,
            boolean financeReady,
            int supplierCount,
            int inventoryItemCount,
            int teamMemberCount,
            int activeShiftCount
    ) {
    }

    private final JdbcTemplate jdbcTemplate;

    public DbBranchOnboarding(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public ReadinessSnapshot getReadiness(int companyId, int branchId) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        TenantSqlIdentifiers.requirePositive(branchId, "branchId");

        List<String> branchNames = jdbcTemplate.query(
                "SELECT \"branchName\" FROM public.\"Branch\" WHERE \"companyId\" = ? AND \"branchId\" = ?",
                (rs, rowNum) -> rs.getString("branchName"),
                companyId,
                branchId
        );
        if (branchNames.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "BRANCH_NOT_FOUND", "Branch was not found");
        }

        boolean storageReady = Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT to_regclass(?) IS NOT NULL AND to_regclass(?) IS NOT NULL " +
                        "AND to_regclass(?) IS NOT NULL AND to_regclass(?) IS NOT NULL",
                Boolean.class,
                TenantSqlIdentifiers.productTable(companyId, branchId),
                TenantSqlIdentifiers.orderTable(companyId, branchId),
                TenantSqlIdentifiers.supplierTable(companyId, branchId),
                TenantSqlIdentifiers.inventoryBranchProductTable(companyId)
        ));

        int categoryCount = count(
                "SELECT COUNT(*) FROM " + TenantSqlIdentifiers.categoryJsonTable(companyId) + " WHERE \"BranchId\" = ?",
                branchId
        );
        int supplierCount = count("SELECT COUNT(*) FROM " + TenantSqlIdentifiers.supplierTable(companyId, branchId));
        int inventoryItemCount = count(
                "SELECT COUNT(*) FROM " + TenantSqlIdentifiers.inventoryBranchProductTable(companyId) +
                        " WHERE branch_id = ? AND is_active = TRUE",
                branchId
        );
        int teamMemberCount = count("SELECT COUNT(*) FROM public.users WHERE \"branchId\" = ?", branchId);
        int activeShiftCount = count(
                "SELECT COUNT(*) FROM " + TenantSqlIdentifiers.hrShiftTable(companyId) +
                        " WHERE branch_id = ? AND is_active = TRUE",
                branchId
        );
        int financeAccountCount = count(
                "SELECT COUNT(*) FROM public.finance_account WHERE company_id = ? AND status = 'active'",
                companyId
        );
        int financeMappingCount = count(
                "SELECT COUNT(*) FROM public.finance_account_mapping " +
                        "WHERE company_id = ? AND branch_id = ? AND status = 'active'",
                companyId,
                branchId
        );
        int openPeriodCount = count(
                "SELECT COUNT(*) FROM public.finance_fiscal_period " +
                        "WHERE company_id = ? AND status IN ('open', 'soft_locked') " +
                        "AND start_date <= CURRENT_DATE AND end_date >= CURRENT_DATE",
                companyId
        );

        return new ReadinessSnapshot(
                branchNames.get(0),
                storageReady,
                categoryCount > 0,
                financeAccountCount > 0 && financeMappingCount > 0 && openPeriodCount > 0,
                supplierCount,
                inventoryItemCount,
                teamMemberCount,
                activeShiftCount
        );
    }

    public Map<String, String> getProgress(int companyId, int branchId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT step_key, status FROM public.branch_onboarding_progress " +
                        "WHERE company_id = ? AND branch_id = ?",
                companyId,
                branchId
        );
        Map<String, String> progress = new HashMap<>();
        for (Map<String, Object> row : rows) {
            progress.put(String.valueOf(row.get("step_key")), String.valueOf(row.get("status")));
        }
        return progress;
    }

    public void saveProgress(int companyId, int branchId, String stepKey, String status, String actor) {
        jdbcTemplate.update(
                "INSERT INTO public.branch_onboarding_progress " +
                        "(company_id, branch_id, step_key, status, updated_by, updated_at, completed_at) " +
                        "VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP, " +
                        "CASE WHEN ? = 'completed' THEN CURRENT_TIMESTAMP ELSE NULL END) " +
                        "ON CONFLICT (company_id, branch_id, step_key) DO UPDATE SET " +
                        "status = EXCLUDED.status, updated_by = EXCLUDED.updated_by, updated_at = CURRENT_TIMESTAMP, " +
                        "completed_at = CASE WHEN EXCLUDED.status = 'completed' THEN CURRENT_TIMESTAMP ELSE NULL END",
                companyId,
                branchId,
                stepKey,
                status,
                actor,
                status
        );
    }

    private int count(String sql, Object... args) {
        Integer result = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return result == null ? 0 : result;
    }
}
