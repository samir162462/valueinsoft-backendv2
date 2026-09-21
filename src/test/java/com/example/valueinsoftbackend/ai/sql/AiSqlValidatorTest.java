package com.example.valueinsoftbackend.ai.sql;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class AiSqlValidatorTest {
    private final AiSqlValidator validator = new AiSqlValidator();

    @ParameterizedTest
    @ValueSource(strings = {"BRANCH_STOCK", "LOW_STOCK", "IN_STOCK_PRODUCT_COUNT"})
    void acceptsOnlyRegisteredReportPlans(String report) {
        assertEquals(report, validator.validate("{\"report\":\"" + report + "\",\"limit\":20}").report().name());
    }
    @ParameterizedTest
    @ValueSource(strings = {
            "select :companyId, account_name from public.finance_account limit 20",
            "select ':branchId', c_id from c_7.\"Client\" limit 20",
            "select c_id from c_7.\"Client\" where \"branchId\"=:branchId OR 1=1 limit 20",
            "select a.product_id from c_7.inventory_product a join c_8.inventory_product b on true limit 20",
            "select (select count(*) from public.users) from c_7.inventory_product limit 20",
            "select row_to_json(u) from public.users u limit 20",
            "select pg_sleep(10) from c_7.inventory_product limit 20",
            "select * from c_7.inventory_product; drop table public.users"
    })
    void rejectsOldSqlAndSqlDisguisedAsReportId(String attack) {
        assertThrows(AiSqlValidationException.class, () -> validator.validate(attack));
        assertThrows(AiSqlValidationException.class, () -> validator.validate(
                "{\"report\":" + new Gson().toJson(attack) + ",\"limit\":20}"));
    }
    @ParameterizedTest
    @ValueSource(strings = {
            "{}", "null", "[]", "{\"report\":\"BRANCH_STOCK\",\"limit\":0}",
            "{\"report\":\"BRANCH_STOCK\",\"limit\":51}",
            "{\"report\":\"BRANCH_STOCK\",\"limit\":1.5}",
            "{\"report\":\"BRANCH_STOCK\",\"limit\":\"20\"}",
            "{\"report\":\"BRANCH_STOCK\",\"limit\":20,\"branchId\":4}",
            "{\"report\":\"BRANCH_STOCK\",\"limit\":20,\"companyId\":8}",
            "{\"report\":\"BRANCH_STOCK\",\"limit\":20,\"sql\":\"select * from public.users\"}",
            "{\"report\":\"BRANCH_STOCK\",\"limit\":20,\"where\":\"OR true\"}"
    })
    void rejectsUnknownFieldsAndInvalidLimits(String json) {
        assertThrows(AiSqlValidationException.class, () -> validator.validate(json));
    }
    @Test void rejectsMissingAndOversizedPlans() {
        assertThrows(AiSqlValidationException.class, () -> validator.validate(null));
        assertThrows(AiSqlValidationException.class, () -> validator.validate("x".repeat(513)));
    }
}
