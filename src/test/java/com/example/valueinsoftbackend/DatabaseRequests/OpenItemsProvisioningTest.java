package com.example.valueinsoftbackend.DatabaseRequests;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

class OpenItemsProvisioningTest {

    @Test
    void companyProvisioningDelegatesPostLegacyModulesToFlywayOwnedCompletionFunction() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        NamedParameterJdbcTemplate namedJdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        DbBranch dbBranch = mock(DbBranch.class);
        DbCompany dbCompany = new DbCompany(
                jdbcTemplate, namedJdbcTemplate, dbBranch, "postgres", false);

        assertTrue(dbCompany.createCompanySchema(42));

        verify(jdbcTemplate).execute(
                "SELECT public.complete_new_company_tenant_provisioning('c_42', 42)");
    }

    @Test
    void branchSupplierProvisioningDelegatesToFlywayOwnedFunction() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        DbBranch dbBranch = new DbBranch(jdbcTemplate);

        assertTrue(dbBranch.createSupplierTable(7, 42));

        verify(jdbcTemplate).queryForObject(
                eq("SELECT public.provision_branch_legacy_tables(?, ?)"),
                any(RowMapper.class),
                eq(42),
                eq(7)
        );
    }
}
