package com.example.valueinsoftbackend.ai.sql;

import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;

/** All identifiers, projections, joins and predicates are owned by the server. */
final class AiSqlReportCompiler {
    private AiSqlReportCompiler() {}

    static String compile(AiSqlPlan plan, long companyId) {
        String schema = TenantSqlIdentifiers.companySchema(companyId);
        String relation = " FROM " + schema + ".inventory_branch_stock_balance st"
                + " JOIN " + schema + ".inventory_product p ON p.product_id = st.product_id"
                + " WHERE st.branch_id = :branchId";
        if (plan.report() == AiSqlPlan.Report.IN_STOCK_PRODUCT_COUNT) {
            return "SELECT COUNT(DISTINCT p.product_id) AS product_count" + relation + " AND st.quantity > 0";
        }
        String projection = "SELECT p.product_id, p.product_name, st.quantity AS quantity_on_hand,"
                + " st.reserved_qty AS reserved_quantity";
        String predicate = plan.report() == AiSqlPlan.Report.LOW_STOCK ? " AND st.quantity > 0 AND st.quantity <= 5" : "";
        return projection + relation + predicate + " ORDER BY p.product_id LIMIT :limit";
    }
}
