package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Config.EndpointOwnership;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.Service.security.TenantScopeGuard;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.*;

@RestController
@RequestMapping("/api/v2/inventory/catalog/organization")
public class SharedCatalogController {
    private final JdbcTemplate jdbc;
    private final AuthorizationService authorization;
    private final TenantScopeGuard scopeGuard;

    public SharedCatalogController(JdbcTemplate jdbc, AuthorizationService authorization, TenantScopeGuard scopeGuard) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.scopeGuard = scopeGuard;
    }

    @GetMapping
    @EndpointOwnership(consumer=EndpointOwnership.Consumer.COMPANY_UI, owner="shared-catalog-settings",
            capability="inventory.item.read", dataScope=EndpointOwnership.DataScope.COMPANY_BRANCH)
    public Map<String, Object> read(Principal principal, @RequestParam int companyId, @RequestParam int branchId) {
        authorize(principal, companyId, branchId, false);
        return snapshot(companyId, branchId);
    }

    public record CategoryCommand(@Size(max=80) String key, @Size(max=100) String nameAr,
                                  @Size(max=100) String nameEn, @Size(max=80) String parentKey,
                                  @Size(max=12) String operation) {}

    @PostMapping("/categories")
    @EndpointOwnership(consumer=EndpointOwnership.Consumer.COMPANY_UI, owner="shared-catalog-settings",
            capability="company.settings.edit", dataScope=EndpointOwnership.DataScope.COMPANY_BRANCH)
    @Transactional
    public Map<String, Object> changeCategory(Principal principal, @RequestParam int companyId,
                                              @RequestParam int branchId, @Valid @RequestBody CategoryCommand command) {
        authorize(principal, companyId, branchId, true);
        lockCompany(companyId);
        try {
            switch (Objects.toString(command.operation(), "")) {
                case "create" -> {
                    validateParent(companyId, null, command.parentKey());
                    validateName(command);
                    String key = "sc-" + UUID.randomUUID();
                    jdbc.update("""
                            INSERT INTO public.catalog_category
                            (tenant_id, category_key, parent_key, name_ar, name_en, sort_order)
                            VALUES (?, ?, ?, ?, ?, COALESCE((SELECT MAX(sort_order)+1 FROM public.catalog_category
                                WHERE tenant_id=? AND parent_key IS NOT DISTINCT FROM ?),1))
                            """, companyId, key, command.parentKey(), name(command.nameAr()), name(command.nameEn()),
                            companyId, command.parentKey());
                }
                case "rename" -> {
                    validateName(command);
                    requireCategory(companyId, command.key());
                    String ar = name(command.nameAr());
                    String en = name(command.nameEn());
                    jdbc.update("UPDATE public.catalog_category SET name_ar=?,name_en=? WHERE tenant_id=? AND category_key=?",
                            ar, en, companyId, command.key());
                    jdbc.update("UPDATE " + TenantSqlIdentifiers.inventoryBranchProductTable(companyId)
                                    + " SET category_name=? WHERE category_key=?",
                            en.isEmpty() ? ar : en, command.key());
                }
                case "move" -> {
                    requireCategory(companyId, command.key());
                    validateParent(companyId, command.key(), command.parentKey());
                    jdbc.update("""
                            UPDATE public.catalog_category SET parent_key=?, sort_order=COALESCE(
                                (SELECT MAX(sort_order)+1 FROM public.catalog_category
                                 WHERE tenant_id=? AND parent_key IS NOT DISTINCT FROM ?),1)
                            WHERE tenant_id=? AND category_key=? AND parent_key IS DISTINCT FROM ?
                            """, command.parentKey(), companyId, command.parentKey(), companyId, command.key(), command.parentKey());
                }
                case "up", "down" -> reorder(companyId, command.key(), command.operation().equals("up"));
                default -> throw invalid("Choose a supported category action");
            }
        } catch (DuplicateKeyException exception) {
            throw new ApiException(HttpStatus.CONFLICT, "CATEGORY_NAME_EXISTS", "A sibling category already uses this name");
        }
        return snapshot(companyId, branchId);
    }

    public record ActivityCommand(@NotNull @Size(max=40) Set<String> companyActivities,
                                  @NotNull @Size(max=40) Set<String> branchActivities) {}

    @PutMapping("/activities")
    @EndpointOwnership(consumer=EndpointOwnership.Consumer.COMPANY_UI, owner="shared-catalog-settings",
            capability="company.settings.edit", dataScope=EndpointOwnership.DataScope.COMPANY_BRANCH)
    @Transactional
    public Map<String, Object> saveActivities(Principal principal, @RequestParam int companyId,
                                              @RequestParam int branchId, @Valid @RequestBody ActivityCommand command) {
        authorize(principal, companyId, branchId, true);
        lockCompany(companyId);
        var options = jdbc.queryForList("SELECT business_line_key FROM public.inventory_business_line WHERE is_active", String.class);
        if (command.companyActivities().isEmpty() || command.branchActivities().isEmpty()
                || !options.containsAll(command.companyActivities())
                || !command.companyActivities().containsAll(command.branchActivities())) {
            throw invalid("Select company activities and at least one of them for the branch");
        }
        jdbc.update("INSERT INTO public.catalog_activity_profile VALUES (?) ON CONFLICT DO NOTHING", companyId);
        for (String activity : command.companyActivities()) {
            jdbc.update("INSERT INTO public.catalog_company_activity VALUES (?,?) ON CONFLICT DO NOTHING", companyId, activity);
        }
        jdbc.update("DELETE FROM public.catalog_branch_activity WHERE tenant_id=? AND branch_id=?", companyId, branchId);
        for (String activity : command.branchActivities()) {
            jdbc.update("INSERT INTO public.catalog_branch_activity VALUES (?,?,?)", companyId, branchId, activity);
        }
        for (String existing : activityKeys("catalog_company_activity", companyId, null)) {
            if (!command.companyActivities().contains(existing)) {
                Boolean inUse = jdbc.queryForObject("""
                        SELECT EXISTS(SELECT 1 FROM public.catalog_branch_activity WHERE tenant_id=? AND activity_key=?)
                        """, Boolean.class, companyId, existing);
                if (Boolean.TRUE.equals(inUse)) {
                    throw new ApiException(HttpStatus.CONFLICT, "ACTIVITY_USED_BY_BRANCH", "Remove this activity from other branches first");
                }
                jdbc.update("DELETE FROM public.catalog_company_activity WHERE tenant_id=? AND activity_key=?", companyId, existing);
            }
        }
        return snapshot(companyId, branchId);
    }

    private List<String> activityKeys(String table, int tenant, Integer branch) {
        String sql = "SELECT activity_key FROM public." + table + " WHERE tenant_id=?";
        return branch == null ? jdbc.queryForList(sql + " ORDER BY activity_key", String.class, tenant)
                : jdbc.queryForList(sql + " AND branch_id=? ORDER BY activity_key", String.class, tenant, branch);
    }

    private Map<String, Object> snapshot(int companyId, int branchId) {
        return Map.of("categories", jdbc.queryForList("""
                        SELECT category_key AS "key", parent_key AS "parentKey", name_ar AS "nameAr", name_en AS "nameEn"
                        FROM public.catalog_category WHERE tenant_id=? ORDER BY sort_order, category_key
                        """, companyId),
                "options", jdbc.queryForList("""
                        SELECT business_line_key AS "key", display_name AS "name"
                        FROM public.inventory_business_line WHERE is_active ORDER BY display_name
                        """),
                "companyActivities", activityKeys("catalog_company_activity", companyId, null),
                "branchActivities", activityKeys("catalog_branch_activity", companyId, branchId));
    }

    private void authorize(Principal principal, int company, int branch, boolean change) {
        var scope = scopeGuard.requireScope(principal.getName(), company, branch);
        authorization.assertAuthenticatedCapability(principal.getName(), scope.companyId(), scope.branchId(),
                change ? "company.settings.edit" : "inventory.item.read");
    }

    private void lockCompany(int companyId) {
        jdbc.queryForObject("SELECT tenant_id FROM public.tenants WHERE tenant_id=? FOR NO KEY UPDATE", Integer.class, companyId);
    }

    private Map<String, Object> requireCategory(int company, String key) {
        return jdbc.queryForList("SELECT parent_key, sort_order FROM public.catalog_category WHERE tenant_id=? AND category_key=?",
                company, key).stream().findFirst().orElseThrow(() -> invalid("Category does not exist"));
    }

    private void validateParent(int company, String key, String parent) {
        while (parent != null) {
            if (parent.equals(key)) throw invalid("A category cannot be moved into itself or its descendants");
            parent = (String) requireCategory(company, parent).get("parent_key");
        }
    }

    private void reorder(int company, String key, boolean up) {
        var category = requireCategory(company, key);
        long order = ((Number) category.get("sort_order")).longValue();
        String direction = up ? "< ? ORDER BY sort_order DESC" : "> ? ORDER BY sort_order ASC";
        var siblings = jdbc.queryForList("SELECT category_key, sort_order FROM public.catalog_category "
                        + "WHERE tenant_id=? AND parent_key IS NOT DISTINCT FROM ? AND sort_order " + direction + " LIMIT 1",
                company, category.get("parent_key"), order);
        if (siblings.isEmpty()) return;
        var sibling = siblings.getFirst();
        jdbc.update("UPDATE public.catalog_category SET sort_order=? WHERE tenant_id=? AND category_key=?",
                sibling.get("sort_order"), company, key);
        jdbc.update("UPDATE public.catalog_category SET sort_order=? WHERE tenant_id=? AND category_key=?",
                order, company, sibling.get("category_key"));
    }

    private static void validateName(CategoryCommand command) {
        if (name(command.nameAr()).isEmpty() && name(command.nameEn()).isEmpty()) {
            throw invalid("Enter an Arabic or English category name");
        }
    }

    private static String name(String value) {
        return value == null ? "" : value.trim();
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "CATALOG_ORGANIZATION_INVALID", message);
    }
}
