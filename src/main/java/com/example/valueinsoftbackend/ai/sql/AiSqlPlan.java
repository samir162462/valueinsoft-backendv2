package com.example.valueinsoftbackend.ai.sql;

/** The model can select a report and row limit, never SQL or tenant identifiers. */
public record AiSqlPlan(Report report, int limit) {
    public enum Report { BRANCH_STOCK, LOW_STOCK, IN_STOCK_PRODUCT_COUNT }
    public AiSqlPlan {
        if (report == null || limit < 1 || limit > 50) {
            throw new AiSqlValidationException("Select an approved report with a limit between 1 and 50.");
        }
    }
}
