package com.example.valueinsoftbackend.reporting.savedview;

import com.example.valueinsoftbackend.DatabaseRequests.DbUsers;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.User;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.reporting.model.ReportDefinitionModels.ReportDefinition;
import com.example.valueinsoftbackend.reporting.registry.ReportRegistry;
import com.example.valueinsoftbackend.reporting.security.ReportAccessService;
import com.example.valueinsoftbackend.reporting.security.ReportAccessService.ReportScope;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Saved report configurations — a named set of filters, groupings and columns.
 *
 * <h2>This is the one table in the reporting stack written from user input</h2>
 * Every other registry table is Flyway-owned, which is what makes SQL
 * interpolation safe in the compiler. Saved views are different: the payload
 * comes from a browser. So it is stored as JSON and **validated against the
 * definition on the way in** — an unknown field or filter key is rejected
 * rather than persisted. That keeps the invariant intact: nothing user-supplied
 * can ever reach the SQL compiler as an identifier.
 *
 * <h2>Visibility</h2>
 * A user sees their own views plus any marked shared for the company. Sharing
 * requires {@code reports.view.manage}, so a cashier cannot publish a view to
 * the whole tenant.
 */
@Service
@Slf4j
public class ReportSavedViewService {

    public static final String MANAGE_CAPABILITY = "reports.view.manage";

    private static final int DEFAULT_MAX_VIEWS = 25;

    private final JdbcTemplate jdbcTemplate;
    private final ReportRegistry registry;
    private final ReportAccessService accessService;
    private final AuthorizationService authorizationService;
    private final DbUsers dbUsers;
    private final ObjectMapper objectMapper;

    public ReportSavedViewService(JdbcTemplate jdbcTemplate,
                                  ReportRegistry registry,
                                  ReportAccessService accessService,
                                  AuthorizationService authorizationService,
                                  DbUsers dbUsers,
                                  ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.registry = registry;
        this.accessService = accessService;
        this.authorizationService = authorizationService;
        this.dbUsers = dbUsers;
        this.objectMapper = objectMapper;
    }

    public record SavedView(long savedViewId,
                            String reportKey,
                            String viewName,
                            String config,
                            boolean shared,
                            boolean isDefault,
                            boolean ownedByMe) {
    }

    public record SaveViewCommand(String viewName, String config, boolean shared, boolean isDefault) {
    }

    // -----------------------------------------------------------------

    /** The caller's own views plus anything shared with the company. */
    @Transactional(readOnly = true)
    public List<SavedView> list(String authenticatedName, String reportKey, Integer requestedCompanyId) {
        ReportDefinition definition = registry.require(reportKey);
        ReportScope scope = accessService.authorizeRun(
                authenticatedName, definition, requestedCompanyId, List.of());
        int userId = resolveUserId(authenticatedName);

        return jdbcTemplate.query("""
                SELECT saved_view_id, report_key, view_name, config::text AS config,
                       is_shared, is_default, owner_user_id
                  FROM public.report_saved_view
                 WHERE company_id = ?
                   AND report_key = ?
                   AND (owner_user_id = ? OR is_shared = TRUE)
                 ORDER BY is_default DESC, lower(view_name)
                """,
                (rs, i) -> new SavedView(
                        rs.getLong("saved_view_id"),
                        rs.getString("report_key"),
                        rs.getString("view_name"),
                        rs.getString("config"),
                        rs.getBoolean("is_shared"),
                        rs.getBoolean("is_default"),
                        rs.getInt("owner_user_id") == userId),
                scope.companyId(), reportKey, userId);
    }

    @Transactional
    public SavedView create(String authenticatedName,
                            String reportKey,
                            Integer requestedCompanyId,
                            SaveViewCommand command) {
        ReportDefinition definition = registry.require(reportKey);
        ReportScope scope = accessService.authorizeRun(
                authenticatedName, definition, requestedCompanyId, List.of());
        int userId = resolveUserId(authenticatedName);

        String name = requireName(command.viewName());
        String config = validateConfig(definition, command.config());

        if (command.shared()) {
            requireManage(authenticatedName, scope.companyId());
        }
        enforceQuota(scope, userId, reportKey);

        // A view is only default for its owner, so clearing is scoped to them.
        if (command.isDefault()) {
            clearDefault(scope.companyId(), reportKey, userId);
        }

        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO public.report_saved_view
                    (company_id, report_key, owner_user_id, view_name, config,
                     is_shared, is_default, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?)
                RETURNING saved_view_id
                """, Long.class,
                scope.companyId(), reportKey, userId, name, config,
                command.shared(), command.isDefault(), userId, userId);

        return new SavedView(id == null ? 0L : id, reportKey, name, config,
                command.shared(), command.isDefault(), true);
    }

    @Transactional
    public SavedView update(String authenticatedName,
                            String reportKey,
                            long savedViewId,
                            Integer requestedCompanyId,
                            SaveViewCommand command) {
        ReportDefinition definition = registry.require(reportKey);
        ReportScope scope = accessService.authorizeRun(
                authenticatedName, definition, requestedCompanyId, List.of());
        int userId = resolveUserId(authenticatedName);

        Integer ownerId = findOwner(scope.companyId(), reportKey, savedViewId);
        if (ownerId == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "REPORT_VIEW_NOT_FOUND", "Saved view not found");
        }
        // Editing someone else's shared view needs the manage capability;
        // otherwise one user could silently rewrite what the whole tenant sees.
        if (ownerId != userId) {
            requireManage(authenticatedName, scope.companyId());
        }
        if (command.shared()) {
            requireManage(authenticatedName, scope.companyId());
        }

        String name = requireName(command.viewName());
        String config = validateConfig(definition, command.config());

        if (command.isDefault()) {
            clearDefault(scope.companyId(), reportKey, userId);
        }

        jdbcTemplate.update("""
                UPDATE public.report_saved_view
                   SET view_name = ?, config = ?::jsonb, is_shared = ?, is_default = ?, updated_by = ?
                 WHERE saved_view_id = ? AND company_id = ? AND report_key = ?
                """,
                name, config, command.shared(), command.isDefault(), userId,
                savedViewId, scope.companyId(), reportKey);

        return new SavedView(savedViewId, reportKey, name, config,
                command.shared(), command.isDefault(), ownerId == userId);
    }

    @Transactional
    public void delete(String authenticatedName,
                       String reportKey,
                       long savedViewId,
                       Integer requestedCompanyId) {
        ReportDefinition definition = registry.require(reportKey);
        ReportScope scope = accessService.authorizeRun(
                authenticatedName, definition, requestedCompanyId, List.of());
        int userId = resolveUserId(authenticatedName);

        Integer ownerId = findOwner(scope.companyId(), reportKey, savedViewId);
        if (ownerId == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "REPORT_VIEW_NOT_FOUND", "Saved view not found");
        }
        if (ownerId != userId) {
            requireManage(authenticatedName, scope.companyId());
        }

        jdbcTemplate.update("""
                DELETE FROM public.report_saved_view
                 WHERE saved_view_id = ? AND company_id = ? AND report_key = ?
                """, savedViewId, scope.companyId(), reportKey);
    }

    // -----------------------------------------------------------------

    /**
     * Rejects anything the definition does not declare.
     *
     * <p>This is the boundary that keeps the compiler's guarantee true. The
     * compiler already refuses unknown keys at run time, but persisting them
     * would mean a saved view that fails every time it is opened, with the
     * error surfacing far from the mistake.
     */
    private String validateConfig(ReportDefinition definition, String rawConfig) {
        if (rawConfig == null || rawConfig.isBlank()) {
            return "{}";
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(rawConfig);
        } catch (Exception e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_VIEW_CONFIG_INVALID",
                    "Saved view configuration is not valid JSON");
        }
        if (!root.isObject()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_VIEW_CONFIG_INVALID",
                    "Saved view configuration must be an object");
        }

        ObjectNode config = (ObjectNode) root;
        validateKeyArray(definition, config, "groupBy", true);
        validateKeyArray(definition, config, "measures", false);
        validateKeyArray(definition, config, "columns", null);

        JsonNode filters = config.get("filters");
        if (filters != null && !filters.isNull()) {
            if (!filters.isObject()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_VIEW_CONFIG_INVALID",
                        "filters must be an object");
            }
            filters.fieldNames().forEachRemaining(filterKey -> {
                if (definition.filter(filterKey).isEmpty()) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_VIEW_UNKNOWN_FILTER",
                            "Unknown filter in saved view: " + filterKey);
                }
            });
        }

        JsonNode sortBy = config.get("sortBy");
        if (sortBy != null && sortBy.isTextual() && !sortBy.asText().isBlank()
                && definition.field(sortBy.asText()).isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_VIEW_UNKNOWN_FIELD",
                    "Unknown sort field in saved view: " + sortBy.asText());
        }

        return config.toString();
    }

    /**
     * @param mustBeDimension true to require dimensions, false to require
     *                        measures, null to accept any declared field
     */
    private void validateKeyArray(ReportDefinition definition,
                                  ObjectNode config,
                                  String property,
                                  Boolean mustBeDimension) {
        JsonNode array = config.get(property);
        if (array == null || array.isNull()) {
            return;
        }
        if (!array.isArray()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_VIEW_CONFIG_INVALID",
                    property + " must be an array");
        }
        for (JsonNode element : array) {
            String key = element.asText();
            var field = definition.field(key);
            if (field.isEmpty()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_VIEW_UNKNOWN_FIELD",
                        "Unknown field in saved view: " + key);
            }
            if (Boolean.TRUE.equals(mustBeDimension) && field.get().isMeasure()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_VIEW_CONFIG_INVALID",
                        "Cannot group by a measure: " + key);
            }
            if (Boolean.FALSE.equals(mustBeDimension) && !field.get().isMeasure()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_VIEW_CONFIG_INVALID",
                        "Not a measure: " + key);
            }
        }
    }

    private void enforceQuota(ReportScope scope, int userId, String reportKey) {
        Integer planLimit = scope.entitlement().intLimit("max_saved_views");
        int limit = planLimit != null && planLimit > 0 ? planLimit : DEFAULT_MAX_VIEWS;

        Integer existing = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM public.report_saved_view
                 WHERE company_id = ? AND owner_user_id = ?
                """, Integer.class, scope.companyId(), userId);

        if (existing != null && existing >= limit) {
            throw new ApiException(HttpStatus.PAYMENT_REQUIRED, "REPORT_VIEW_QUOTA_EXCEEDED",
                    "Saved view limit reached for the current plan (" + limit + ")");
        }
        // reportKey is not part of the quota on purpose: the cost being
        // limited is storage per tenant, not variety per report.
        log.debug("Saved view quota check passed for {} on {}", userId, reportKey);
    }

    private void clearDefault(int companyId, String reportKey, int userId) {
        jdbcTemplate.update("""
                UPDATE public.report_saved_view
                   SET is_default = FALSE
                 WHERE company_id = ? AND report_key = ? AND owner_user_id = ? AND is_default
                """, companyId, reportKey, userId);
    }

    private Integer findOwner(int companyId, String reportKey, long savedViewId) {
        List<Integer> owners = jdbcTemplate.query("""
                SELECT owner_user_id FROM public.report_saved_view
                 WHERE saved_view_id = ? AND company_id = ? AND report_key = ?
                """, (rs, i) -> rs.getInt("owner_user_id"), savedViewId, companyId, reportKey);
        return owners.isEmpty() ? null : owners.get(0);
    }

    private void requireManage(String authenticatedName, int companyId) {
        authorizationService.assertAuthenticatedCapability(
                authenticatedName, companyId, null, MANAGE_CAPABILITY);
    }

    private String requireName(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_VIEW_NAME_REQUIRED",
                    "A saved view needs a name");
        }
        if (trimmed.length() > 120) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "REPORT_VIEW_NAME_TOO_LONG",
                    "Saved view name is too long");
        }
        return trimmed;
    }

    private int resolveUserId(String authenticatedName) {
        String userName = authenticatedName != null && authenticatedName.contains(" : ")
                ? authenticatedName.split(" : ", 2)[0].trim()
                : String.valueOf(authenticatedName).trim();

        User user = dbUsers.getUser(userName);
        if (user == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "User not found");
        }
        return user.getUserId();
    }
}
