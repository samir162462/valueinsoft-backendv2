package com.example.valueinsoftbackend.DatabaseRequests;

import lombok.extern.slf4j.Slf4j;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Branch;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import org.springframework.http.HttpStatus;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Component
@Slf4j
public class DbBranch {

    public record BranchCreation(int branchId, boolean created) {
    }

    private record PersistedBranchCreation(
            int branchId,
            String branchName,
            String branchLocation,
            String branchMajor,
            boolean created
    ) {
    }

    private static final RowMapper<Branch> BRANCH_ROW_MAPPER = new RowMapper<>() {
        @Override
        public Branch mapRow(ResultSet rs, int rowNum) throws SQLException {
            return new Branch(
                    rs.getInt("branchId"),
                    rs.getInt("companyId"),
                    rs.getString("branchName"),
                    rs.getString("branchLocation"),
                    rs.getTimestamp("branchEstTime"));
        }
    };

    private final JdbcTemplate jdbcTemplate;

    public DbBranch(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<Branch> getBranchByCompanyId(int companyId) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        String sql = "SELECT \"branchId\", \"branchName\", \"branchLocation\", \"companyId\", \"branchEstTime\" " +
                "FROM public.\"Branch\" WHERE \"companyId\" = ?";
        return jdbcTemplate.query(sql, BRANCH_ROW_MAPPER, companyId);
    }

    public Branch getBranchById(int branchId) {
        TenantSqlIdentifiers.requirePositive(branchId, "branchId");
        String sql = "SELECT \"branchId\", \"branchName\", \"branchLocation\", \"companyId\", \"branchEstTime\" " +
                "FROM public.\"Branch\" WHERE \"branchId\" = ?";
        List<Branch> branches = jdbcTemplate.query(sql, BRANCH_ROW_MAPPER, branchId);
        if (branches.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "BRANCH_NOT_FOUND", "Branch was not found");
        }
        return branches.get(0);
    }

    public List<Branch> getAllBranches() {
        String sql = "SELECT \"branchId\", \"branchName\", \"branchLocation\", \"companyId\", \"branchEstTime\" " +
                "FROM public.\"Branch\"";
        return jdbcTemplate.query(sql, BRANCH_ROW_MAPPER);
    }

    public int getBranchIdByCompanyNameAndBranchName(int companyId, String branchName) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        String sql = "SELECT \"branchId\" FROM public.\"Branch\" WHERE \"companyId\" = ? AND \"branchName\" = ?";
        try {
            Integer branchId = jdbcTemplate.queryForObject(sql, Integer.class, companyId, branchName);
            return branchId == null ? -1 : branchId;
        } catch (Exception e) {
            log.debug("Unable to resolve branch id for company {} and branch {}", companyId, branchName, e);
            return -1;
        }
    }

    public int createBranchWithTables(String branchName, String branchLocation, int companyId) {
        return createBranchWithTables(
                branchName,
                branchLocation,
                "Mobiles",
                companyId,
                UUID.randomUUID()
        ).branchId();
    }

    public BranchCreation createBranchWithTables(String branchName,
                                                 String branchLocation,
                                                 String branchMajor,
                                                 int companyId,
                                                 UUID creationRequestId) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        UUID effectiveRequestId = creationRequestId == null ? UUID.randomUUID() : creationRequestId;
        String effectiveMajor = branchMajor == null || branchMajor.isBlank() ? "Mobiles" : branchMajor;
        String insertBranchSql = """
                INSERT INTO public."Branch"
                    ("branchName", "branchLocation", "branchMajor", "companyId", "branchEstTime", "creationRequestId")
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, ?)
                ON CONFLICT ("companyId", "creationRequestId")
                    WHERE "creationRequestId" IS NOT NULL
                DO UPDATE SET "creationRequestId" = EXCLUDED."creationRequestId"
                RETURNING "branchId", "branchName", "branchLocation", "branchMajor", (xmax = 0) AS created
                """;

        PersistedBranchCreation persisted;
        try {
            persisted = jdbcTemplate.queryForObject(
                    insertBranchSql,
                    (rs, rowNum) -> new PersistedBranchCreation(
                            rs.getInt("branchId"),
                            rs.getString("branchName"),
                            rs.getString("branchLocation"),
                            rs.getString("branchMajor"),
                            rs.getBoolean("created")
                    ),
                    branchName,
                    branchLocation,
                    effectiveMajor,
                    companyId,
                    effectiveRequestId
            );
        } catch (DuplicateKeyException duplicate) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "BRANCH_NAME_EXISTS",
                    "A branch with this name already exists in the company"
            );
        }

        if (persisted == null) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "BRANCH_CREATE_FAILED",
                    "Branch could not be created");
        }
        if (!Objects.equals(persisted.branchName(), branchName)
                || !Objects.equals(persisted.branchLocation(), branchLocation)
                || !Objects.equals(persisted.branchMajor(), effectiveMajor)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "BRANCH_CREATION_REQUEST_REUSED",
                    "creationRequestId was already used with different branch details"
            );
        }

        int branchId = persisted.branchId();
        if (!provisionBranchTables(branchId, companyId)) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "BRANCH_PROVISION_FAILED",
                    "Branch tables could not be provisioned");
        }

        // The reporting semantic layer unions one shard per branch, so a new
        // branch is invisible to every report until the rpt_* views are
        // regenerated. See docs/reporting/REPORTING_MASTER_PLAN.md §2.2.
        rebuildReportingViews(companyId);

        return new BranchCreation(branchId, persisted.created());
    }

    /**
     * Regenerates the tenant's rpt_* semantic-layer views (Flyway V196) and
     * ensures its fact tables exist (V197).
     *
     * <p>Must run after any change to the set of branch-sharded tables:
     * creating a branch adds a shard that the UNION ALL views do not yet know
     * about, and deleting one drops shards with CASCADE, which also drops the
     * views built on them.
     *
     * <p>Failures are logged rather than thrown: reporting is a read-side
     * concern and must never fail a branch write. A stale or missing view is
     * repaired by the next call, by the nightly repair pass, and is reported by
     * {@code public.rpt_tenant_schema_drift_all()} (V194) in the meantime.
     */
    private void rebuildReportingViews(int companyId) {
        try {
            String schemaName = TenantSqlIdentifiers.companySchema(companyId);
            // queryForList, not update(): these are SELECTs over void-returning
            // functions, and PgJDBC rejects executeUpdate on a statement that
            // produces a result set.
            jdbcTemplate.queryForList("SELECT public.ensure_reporting_views_for_tenant(?, ?)", schemaName, companyId);
            jdbcTemplate.queryForList("SELECT public.ensure_reporting_facts_for_tenant(?, ?)", schemaName, companyId);
            log.info("Rebuilt reporting semantic layer for company {}", companyId);
        } catch (Exception e) {
            log.error("Failed to rebuild reporting semantic layer for company {}; "
                    + "reports may be stale until the next repair pass", companyId, e);
        }
    }

    public String addBranch(String branchName, String branchLocation, int companyId) {
        createBranchWithTables(branchName, branchLocation, companyId);
        return "The Branch added!";
    }

    public boolean deleteBranch(int branchId, int companyId) {
        TenantSqlIdentifiers.requirePositive(branchId, "branchId");
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");

        try {
            int deleted = jdbcTemplate.update(
                    "DELETE FROM public.\"Branch\" WHERE \"branchId\" = ? AND \"companyId\" = ?",
                    branchId,
                    companyId
            );
            if (deleted == 0) {
                return false;
            }
            jdbcTemplate.execute(
                    "DROP TABLE IF EXISTS " + TenantSqlIdentifiers.orderDetailTable(companyId, branchId) + " CASCADE");
            jdbcTemplate.execute(
                    "DROP TABLE IF EXISTS " + TenantSqlIdentifiers.orderTable(companyId, branchId) + " CASCADE");
            jdbcTemplate.execute(
                    "DROP TABLE IF EXISTS " + TenantSqlIdentifiers.productTable(companyId, branchId) + " CASCADE");
            jdbcTemplate.execute("DROP TABLE IF EXISTS "
                    + TenantSqlIdentifiers.inventoryTransactionsTable(companyId, branchId) + " CASCADE");
            jdbcTemplate.execute(
                    "DROP TABLE IF EXISTS " + TenantSqlIdentifiers.supplierTable(companyId, branchId) + " CASCADE");
            // Those DROPs are CASCADE, which also removes every rpt_* view built
            // over the dropped shards. Rebuild immediately so reporting is not
            // left broken by a branch deletion.
            rebuildReportingViews(companyId);
            log.info("Deleted branch {} for company {}", branchId, companyId);
            return true;
        } catch (Exception e) {
            log.error("Failed to delete branch {} for company {}", branchId, companyId, e);
            return false;
        }
    }

    public boolean createPosProductTable(int branchId, int companyId) {
        return provisionBranchTables(branchId, companyId);
    }

    public boolean createOrderTable(int branchId, int companyId) {
        return provisionBranchTables(branchId, companyId);
    }

    public boolean createSupplierTable(int branchId, int companyId) {
        return provisionBranchTables(branchId, companyId);
    }

    public boolean createTransactionTable(int branchId, int companyId) {
        return provisionBranchTables(branchId, companyId);
    }

    public boolean createOrderDetailsTable(int branchId, int companyId) {
        return provisionBranchTables(branchId, companyId);
    }

    private boolean provisionBranchTables(int branchId, int companyId) {
        TenantSqlIdentifiers.requirePositive(branchId, "branchId");
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        try {
            jdbcTemplate.queryForObject(
                    "SELECT public.provision_branch_legacy_tables(?, ?)",
                    (rs, rowNum) -> Boolean.TRUE,
                    companyId,
                    branchId
            );
            log.info("Provisioned Flyway-owned branch tables for company {} branch {}", companyId, branchId);
            return true;
        } catch (Exception e) {
            log.error("Failed to provision branch tables for company {} branch {}", companyId, branchId, e);
            return false;
        }
    }
}
