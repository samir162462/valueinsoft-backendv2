package com.example.valueinsoftbackend.Config;

import lombok.extern.slf4j.Slf4j;

import com.example.valueinsoftbackend.notification.config.NotificationProperties;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@ConditionalOnProperty(
        prefix = "vls.schema-compatibility",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true
)
@Slf4j
public class SchemaCompatibilityInitializer implements ApplicationRunner {
    private static final int PASSWORD_COLUMN_LENGTH = 100;

    private final JdbcTemplate jdbcTemplate;
    private final NotificationProperties notificationProperties;

    public SchemaCompatibilityInitializer(JdbcTemplate jdbcTemplate,
                                          NotificationProperties notificationProperties) {
        this.jdbcTemplate = jdbcTemplate;
        this.notificationProperties = notificationProperties;
    }

    @Override
    public void run(ApplicationArguments args) {
        widenUsersPasswordColumn("public");
        ensurePasswordResetRequiredColumn();

        List<String> tenantSchemas = jdbcTemplate.queryForList(
                "SELECT schema_name FROM information_schema.schemata " +
                        "WHERE schema_name ~ '^c_[0-9]+$' ORDER BY schema_name",
                String.class
        );
        boolean notificationBootstrapAvailable = notificationProperties.isEnabled()
                && notificationBootstrapAvailable();

        for (String schemaName : tenantSchemas) {
            widenUsersPasswordColumn(schemaName);
            if (notificationBootstrapAvailable) {
                bootstrapNotificationTenant(schemaName);
            }
        }
    }

    private void widenUsersPasswordColumn(String schemaName) {
        Integer currentLength = jdbcTemplate.query(
                "SELECT character_maximum_length FROM information_schema.columns " +
                        "WHERE table_schema = ? AND table_name = ? AND column_name = ?",
                rs -> {
                    if (!rs.next()) {
                        return null;
                    }
                    Object value = rs.getObject(1);
                    return value instanceof Number number ? number.intValue() : null;
                },
                schemaName,
                "users",
                "userPassword"
        );

        if (currentLength == null || currentLength >= PASSWORD_COLUMN_LENGTH) {
            return;
        }

        String validatedSchema = TenantSqlIdentifiers.requireSchemaName(schemaName);
        String sql = "ALTER TABLE " + validatedSchema + ".\"users\" ALTER COLUMN \"userPassword\" TYPE character varying(" +
                PASSWORD_COLUMN_LENGTH + ")";
        jdbcTemplate.execute(sql);
        log.info("Updated {}.users.userPassword to varchar({}) for BCrypt compatibility", schemaName, PASSWORD_COLUMN_LENGTH);
    }

    private void ensurePasswordResetRequiredColumn() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = ? AND table_name = ? AND column_name = ?",
                Integer.class,
                "public",
                "users",
                "password_reset_required"
        );

        if (count != null && count > 0) {
            return;
        }

        jdbcTemplate.execute("ALTER TABLE public.users ADD COLUMN password_reset_required BOOLEAN NOT NULL DEFAULT FALSE");
        log.info("Added public.users.password_reset_required for admin password reset lifecycle");
    }

    private void bootstrapNotificationTenant(String schemaName) {
        String validatedSchema = TenantSqlIdentifiers.requireSchemaName(schemaName);
        jdbcTemplate.execute("SELECT public.notification_bootstrap_tenant('" + validatedSchema + "')");
        log.debug("Verified Notification Center schema objects for {}", validatedSchema);
    }

    private boolean notificationBootstrapAvailable() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.routines " +
                        "WHERE routine_schema = ? AND routine_name = ?",
                Integer.class,
                "public",
                "notification_bootstrap_tenant"
        );
        return count != null && count > 0;
    }
}
