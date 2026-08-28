package com.example.valueinsoftbackend.reporting.security;

import com.example.valueinsoftbackend.DatabaseRequests.DbBranch;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Branch;
import com.example.valueinsoftbackend.Model.Configuration.ResolvedCapabilityConfig;
import com.example.valueinsoftbackend.Service.security.AuthenticatedEffectiveConfigurationService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.Service.security.TenantScopeGuard;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.PlanMode;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportDefinition;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The two gates every report must pass, plus the scope the engine is allowed to read.
 *
 * <h2>Gate 1 — capability</h2>
 * Delegated to {@link AuthorizationService}, which resolves tenant membership
 * before evaluating any grant, so a foreign {@code companyId} is rejected
 * before a capability is even considered.
 *
 * <h2>Gate 2 — plan policy</h2>
 * {@code package_module_policies} for the tenant's package must enable the
 * report's {@code plan_module_id} at a {@code mode} at least as deep as the
 * report's {@code min_plan_mode}. Capability and plan are independent: a
 * Cashier at an enterprise tenant still cannot open the P&L, and an Owner at a
 * starter tenant still cannot open the forecast.
 *
 * <h2>Scope</h2>
 * The set of branches a request may read is derived from the user's grant
 * scope, never from the request. A request may NARROW that set; it can never
 * widen it. This is the property the Phase 1 exit criteria test asserts for
 * every registered report against every role.
 */
@Service
@Slf4j
public class ReportAccessService {

    /** Opening the catalog at all. */
    public static final String CATALOG_CAPABILITY = "reports.catalog.view";

    /**
     * Being shown an AI interpretation of a report (V210).
     *
     * <p>Separate from the report's own capability on purpose. Reading the
     * numbers and being handed a machine's reading of them are different
     * permissions, and narrative generation costs money per call — an operator
     * needs to be able to grant the reports without granting the spend.
     */
    public static final String NARRATIVE_CAPABILITY = "reports.narrative.view";

    private final AuthorizationService authorizationService;
    private final AuthenticatedEffectiveConfigurationService configurationService;
    private final TenantScopeGuard tenantScopeGuard;
    private final DbBranch dbBranch;
    private final JdbcTemplate jdbcTemplate;

    public ReportAccessService(AuthorizationService authorizationService,
                               AuthenticatedEffectiveConfigurationService configurationService,
                               TenantScopeGuard tenantScopeGuard,
                               DbBranch dbBranch,
                               JdbcTemplate jdbcTemplate) {
        this.authorizationService = authorizationService;
        this.configurationService = configurationService;
        this.tenantScopeGuard = tenantScopeGuard;
        this.dbBranch = dbBranch;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Full authorization for running a report.
     *
     * @param requestedBranchIds branches the client asked for; may narrow the
     *                           allowed set but never widen it. Empty means
     *                           "everything I am entitled to".
     */
    public ReportScope authorizeRun(String authenticatedName,
                                    ReportDefinition definition,
                                    Integer requestedCompanyId,
                                    List<Integer> requestedBranchIds) {

        // Resolve the authoritative tenant first. This throws
        // TENANT_ACCESS_DENIED before any capability is evaluated.
        TenantScopeGuard.ResolvedTenantScope tenant =
                tenantScopeGuard.requireScope(authenticatedName, requestedCompanyId, null);
        int companyId = tenant.companyId();

        authorizationService.assertAuthenticatedCapability(
                authenticatedName, companyId, null, CATALOG_CAPABILITY);
        authorizationService.assertAuthenticatedCapability(
                authenticatedName, companyId, null, definition.capabilityKey());

        PlanEntitlement entitlement = requirePlanEntitlement(companyId, definition);

        GrantScope grantScope = resolveGrantScope(authenticatedName, companyId, definition);
        List<Integer> allowed = resolveAllowedBranches(authenticatedName, companyId, grantScope);
        List<Integer> effective = intersect(allowed, requestedBranchIds);

        if (effective.isEmpty()) {
            // Either the tenant has no branches, or the client asked only for
            // branches it cannot see. Both are a 403, not an empty result set:
            // returning zero rows would let a caller probe which branches exist.
            throw new ApiException(HttpStatus.FORBIDDEN, "REPORT_SCOPE_EMPTY",
                    "No branches are in scope for this report");
        }

        boolean narrowed = grantScope == GrantScope.BRANCH
                || (!requestedBranchIds.isEmpty() && effective.size() < requestedBranchIds.size());

        return new ReportScope(companyId, effective, grantScope == GrantScope.COMPANY, narrowed, entitlement);
    }

    /** Catalog listing: which reports may this user see at all? */
    public boolean canSee(String authenticatedName, int companyId, ReportDefinition definition,
                          Map<String, PlanEntitlement> entitlementCache) {
        PlanEntitlement entitlement = entitlementCache.computeIfAbsent(
                definition.planModuleId(), moduleId -> lookupEntitlement(companyId, moduleId));
        if (!entitlement.enabled() || !entitlement.mode().atLeast(definition.minPlanMode())) {
            return false;
        }
        return authorizationService.hasAuthenticatedCapability(
                authenticatedName, companyId, null, definition.capabilityKey());
    }

    /**
     * The extra gate in front of a narrative.
     *
     * <p>Called <em>after</em> {@link #authorizeRun}, never instead of it: a
     * narrative is generated from a report result, so the caller must already
     * have been entitled to that result. This only adds the question "may this
     * user be shown an AI reading of it?", and refusing here must not reveal
     * anything about data the user could not otherwise see.
     */
    public void assertNarrativeAccess(String authenticatedName, int companyId, ReportDefinition definition) {
        authorizationService.assertAuthenticatedCapability(
                authenticatedName, companyId, null, NARRATIVE_CAPABILITY);

        if (!definition.supportsNarrative()) {
            // Not a permission failure. Some reports are row-level registers
            // where a summary restates the totals row and teaches people the
            // button is noise (see V210).
            throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_NARRATIVE_UNSUPPORTED",
                    "This report does not support narrative summaries");
        }
    }

    public TenantScopeGuard.ResolvedTenantScope requireCatalogAccess(String authenticatedName,
                                                                     Integer requestedCompanyId) {
        TenantScopeGuard.ResolvedTenantScope tenant =
                tenantScopeGuard.requireScope(authenticatedName, requestedCompanyId, null);
        authorizationService.assertAuthenticatedCapability(
                authenticatedName, tenant.companyId(), null, CATALOG_CAPABILITY);
        return tenant;
    }

    // -----------------------------------------------------------------
    // Plan gate
    // -----------------------------------------------------------------

    private PlanEntitlement requirePlanEntitlement(int companyId, ReportDefinition definition) {
        PlanEntitlement entitlement = lookupEntitlement(companyId, definition.planModuleId());
        if (!entitlement.enabled()) {
            throw new ApiException(HttpStatus.PAYMENT_REQUIRED, "REPORT_PLAN_UPGRADE_REQUIRED",
                    "This report is not included in the current plan");
        }
        if (!entitlement.mode().atLeast(definition.minPlanMode())) {
            throw new ApiException(HttpStatus.PAYMENT_REQUIRED, "REPORT_PLAN_TIER_TOO_LOW",
                    "This report requires the " + definition.minPlanMode().name().toLowerCase(Locale.ROOT)
                            + " reporting tier");
        }
        return entitlement;
    }

    /**
     * A tenant's package lives on {@code public.tenants.package_id}, keyed to
     * {@code Company.id}. Tenant-level overrides in
     * {@code tenant_module_overrides} are intentionally not consulted here yet —
     * Phase 2 wires them in once the override semantics for reporting depth are
     * agreed. Until then the package policy is the single answer, which is
     * predictable and easy to explain to a customer.
     */
    private PlanEntitlement lookupEntitlement(int companyId, String planModuleId) {
        List<PlanEntitlement> rows = jdbcTemplate.query("""
                SELECT p.enabled,
                       COALESCE(p.mode, 'basic')             AS mode,
                       COALESCE(p.limits, '{}'::jsonb)::text AS limits
                  FROM public.tenants t
                  JOIN public.package_module_policies p
                    ON p.package_id = t.package_id
                   AND p.module_id  = ?
                 WHERE t.tenant_id = ?
                 LIMIT 1
                """, (rs, i) -> new PlanEntitlement(
                        rs.getBoolean("enabled"),
                        PlanMode.of(rs.getString("mode")),
                        rs.getString("limits")),
                planModuleId, companyId);

        if (!rows.isEmpty()) {
            return rows.get(0);
        }
        // No tenants row, or a package with no policy for this module. Fall
        // back to starter rather than denying outright: an unprovisioned or
        // mid-migration tenant should still see its operational reports, and
        // starter is the least-privilege choice.
        return jdbcTemplate.query("""
                SELECT p.enabled,
                       COALESCE(p.mode, 'basic')          AS mode,
                       COALESCE(p.limits, '{}'::jsonb)::text AS limits
                  FROM public.package_module_policies p
                 WHERE p.package_id = 'starter' AND p.module_id = ?
                 LIMIT 1
                """, (rs, i) -> new PlanEntitlement(
                        rs.getBoolean("enabled"),
                        PlanMode.of(rs.getString("mode")),
                        rs.getString("limits")),
                planModuleId)
                .stream().findFirst()
                .orElse(new PlanEntitlement(false, PlanMode.BASIC, "{}"));
    }

    // -----------------------------------------------------------------
    // Scope
    // -----------------------------------------------------------------

    /**
     * Determines whether the user holds the report's capability company-wide or
     * only for a branch. Owners are company-wide by definition; everyone else
     * is decided by the {@code scope_type} on the resolved grant.
     */
    private GrantScope resolveGrantScope(String authenticatedName, int companyId, ReportDefinition definition) {
        if (isOwnerPrincipal(authenticatedName)) {
            return GrantScope.COMPANY;
        }

        ArrayList<ResolvedCapabilityConfig> capabilities =
                configurationService.getEffectiveCapabilitiesForAuthenticatedUser(
                        authenticatedName, companyId, null);

        GrantScope widest = GrantScope.BRANCH;
        for (ResolvedCapabilityConfig capability : capabilities) {
            if (!definition.capabilityKey().equals(capability.getCapabilityKey())) {
                continue;
            }
            if (!"allow".equalsIgnoreCase(capability.getGrantMode())) {
                continue;
            }
            if ("company".equalsIgnoreCase(capability.getScopeType())) {
                return GrantScope.COMPANY;
            }
        }
        return widest;
    }

    private List<Integer> resolveAllowedBranches(String authenticatedName, int companyId, GrantScope scope) {
        List<Branch> branches = dbBranch.getBranchByCompanyId(companyId);
        if (scope == GrantScope.COMPANY) {
            List<Integer> all = new ArrayList<>(branches.size());
            for (Branch branch : branches) {
                all.add(branch.getBranchID());
            }
            return all;
        }

        // Branch-scoped: the user's own branch, validated against the company.
        TenantScopeGuard.ResolvedTenantScope resolved =
                tenantScopeGuard.requireScope(authenticatedName, companyId, null);
        Integer branchId = resolved.branchId();
        if (branchId == null || branchId <= 0) {
            return List.of();
        }
        return List.of(branchId);
    }

    /**
     * Intersects what the client asked for with what the role permits.
     * An empty request means "everything permitted".
     */
    private List<Integer> intersect(List<Integer> allowed, List<Integer> requested) {
        if (requested == null || requested.isEmpty()) {
            return allowed;
        }
        Set<Integer> allowedSet = new LinkedHashSet<>(allowed);
        List<Integer> result = new ArrayList<>();
        for (Integer branchId : requested) {
            if (branchId != null && allowedSet.contains(branchId)) {
                result.add(branchId);
            }
        }
        return result;
    }

    private boolean isOwnerPrincipal(String value) {
        if (value == null || !value.contains(" : ")) {
            return false;
        }
        String[] parts = value.split(" : ", 2);
        return parts.length == 2 && "Owner".equalsIgnoreCase(parts[1].trim());
    }

    private enum GrantScope { COMPANY, BRANCH }

    /**
     * Resolved, authoritative execution scope.
     *
     * @param branchIds     the ONLY branches the compiled SQL may read
     * @param companyWide   true when the grant was company-scoped
     * @param scopeNarrowed true when the engine reduced what the client asked for
     */
    public record ReportScope(int companyId,
                              List<Integer> branchIds,
                              boolean companyWide,
                              boolean scopeNarrowed,
                              PlanEntitlement entitlement) {
    }

    /** A tenant's commercial entitlement for one reporting feature module. */
    public record PlanEntitlement(boolean enabled, PlanMode mode, String limitsJson) {

        /**
         * Reads a numeric cap out of the policy's {@code limits} jsonb, e.g.
         * {@code max_rows} or {@code max_export_rows}.
         *
         * <p>Parsed leniently on purpose: a malformed or missing limits payload
         * must fall back to the caller's default rather than break every report
         * for that tenant. Deliberately not a full JSON parse — this runs on
         * every report execution and the shape is a flat object of integers
         * written by a Flyway migration, not arbitrary client input.
         */
        public Integer intLimit(String key) {
            if (limitsJson == null || limitsJson.isBlank() || key == null) {
                return null;
            }
            try {
                int keyIndex = limitsJson.indexOf('"' + key + '"');
                if (keyIndex < 0) {
                    return null;
                }
                int colon = limitsJson.indexOf(':', keyIndex);
                if (colon < 0) {
                    return null;
                }
                int cursor = colon + 1;
                while (cursor < limitsJson.length() && Character.isWhitespace(limitsJson.charAt(cursor))) {
                    cursor++;
                }
                int start = cursor;
                while (cursor < limitsJson.length() && Character.isDigit(limitsJson.charAt(cursor))) {
                    cursor++;
                }
                return cursor > start ? Integer.parseInt(limitsJson.substring(start, cursor)) : null;
            } catch (RuntimeException e) {
                return null;
            }
        }
    }
}
