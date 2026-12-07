package com.example.valueinsoftbackend.Service.inventory;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

public final class CatalogActivityRules {
    private CatalogActivityRules() {}

    public static void requireNewProductAllowed(NamedParameterJdbcTemplate jdbc, int companyId, int branchId,
                                                String activity) {
        Boolean allowed = jdbc.queryForObject("""
                SELECT NOT EXISTS(SELECT 1 FROM public.catalog_activity_profile WHERE tenant_id=:company)
                    OR EXISTS(SELECT 1 FROM public.catalog_branch_activity
                               WHERE tenant_id=:company AND branch_id=:branch AND activity_key=:activity)
                    OR (NOT EXISTS(SELECT 1 FROM public.catalog_branch_activity
                                   WHERE tenant_id=:company AND branch_id=:branch)
                        AND EXISTS(SELECT 1 FROM public.catalog_company_activity WHERE tenant_id=:company AND activity_key=:activity))
                """, new MapSqlParameterSource("company",companyId).addValue("branch",branchId).addValue("activity",activity),
                Boolean.class);
        if (!Boolean.TRUE.equals(allowed)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CATALOG_ACTIVITY_DISABLED",
                    "This business activity is not enabled for the branch");
        }
    }
}
