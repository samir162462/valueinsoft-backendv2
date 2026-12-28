package com.example.valueinsoftbackend.DatabaseRequests;

import com.example.valueinsoftbackend.Config.BillingProperties;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

@EnabledIfEnvironmentVariable(named = "WEBADMIN_DISPOSABLE_PORT", matches = "[0-9]+")
class PlatformDirectoryPostgresTest {
    @Test void queriesMigratedLocalDatabase() {
        var source = new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:" +
                System.getenv("WEBADMIN_DISPOSABLE_PORT") + "/webadmin_directory_test",
                "postgres", System.getenv("WEBADMIN_DISPOSABLE_PASSWORD"));
        Flyway.configure().dataSource(source).locations("classpath:db/migration").load().migrate();
        var db = new DbPlatformAdminReadModels(new JdbcTemplate(source),
                new NamedParameterJdbcTemplate(source), new BillingProperties());
        for (String scope : new String[]{"", "branches", "unpaid", "subscribed", "locked"}) {
            for (String sort : new String[]{"name", "-status", "plan", "-branches", "users", "-unpaid", "created"}) {
                var result = db.getCompanies("no-such-company-or-branch", null, null, null, scope, sort, 1, 20);
                assertEquals(0L, result.getTotalItems());
                assertEquals(0, result.getItems().size());
            }
        }
    }
}
