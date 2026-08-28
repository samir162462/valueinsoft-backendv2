package com.example.valueinsoftbackend.DatabaseRequests;

import com.example.valueinsoftbackend.Model.Billing.CompanySubscriptionOperationsModels.BranchUsageItem;
import com.example.valueinsoftbackend.Model.Billing.CompanySubscriptionOperationsModels.LedgerItem;
import com.example.valueinsoftbackend.Model.Billing.CompanySubscriptionOperationsModels.Page;
import com.example.valueinsoftbackend.Model.Billing.CompanySubscriptionOperationsModels.PaymentItem;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;

@Repository
public class DbCompanySubscriptionOperations {

    private static final String BRANCH_ID_FROM_INVOICE = "CASE " +
            "WHEN bi.source_type = 'branch_subscription' THEN bs.branch_id " +
            "WHEN bi.source_type = 'balance_top_up' AND COALESCE(bi.metadata_json ->> 'branchId', '') ~ '^[0-9]+$' " +
            "THEN (bi.metadata_json ->> 'branchId')::INTEGER ELSE NULL END";

    private final NamedParameterJdbcTemplate jdbc;

    public DbCompanySubscriptionOperations(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public AccountSnapshot findAccount(int companyId, String currencyCode) {
        List<AccountSnapshot> rows = jdbc.query(
                "SELECT status, available_balance FROM public.billing_accounts " +
                        "WHERE company_id = :companyId AND UPPER(currency_code) = :currencyCode",
                baseParams(companyId, currencyCode),
                (rs, rowNum) -> new AccountSnapshot(rs.getString("status"), money(rs.getBigDecimal("available_balance")))
        );
        return rows.isEmpty() ? null : rows.get(0);
    }

    public SummaryAmounts findSummaryAmounts(int companyId,
                                             String currencyCode,
                                             Timestamp from,
                                             Timestamp toExclusive) {
        MapSqlParameterSource params = periodParams(companyId, currencyCode, from, toExclusive);
        LedgerTotals ledger = jdbc.queryForObject(
                "SELECT " +
                        "COALESCE(SUM(CASE WHEN direction = 'CREDIT' AND " +
                        "(transaction_type = 'TOP_UP' OR funding_source IN ('ONLINE_TOP_UP','BANK_TRANSFER_TOP_UP','CASH_TOP_UP')) " +
                        "THEN amount ELSE 0 END), 0) AS settled_topups, " +
                        "COALESCE(SUM(CASE WHEN direction = 'CREDIT' THEN amount ELSE 0 END), 0) AS total_credits, " +
                        "COALESCE(SUM(CASE WHEN direction = 'DEBIT' AND transaction_type = 'INVOICE_BALANCE_SETTLEMENT' " +
                        "THEN amount ELSE 0 END), 0) AS subscription_deductions " +
                        "FROM public.billing_account_ledger " +
                        "WHERE company_id = :companyId AND UPPER(currency_code) = :currencyCode " +
                        "AND created_at >= :fromTs AND created_at < :toTs",
                params,
                (rs, rowNum) -> new LedgerTotals(
                        money(rs.getBigDecimal("settled_topups")),
                        money(rs.getBigDecimal("total_credits")),
                        money(rs.getBigDecimal("subscription_deductions"))
                )
        );

        BigDecimal directProviderPayments = jdbc.queryForObject(
                "SELECT COALESCE(SUM(bpa.allocated_amount), 0) " +
                        "FROM public.billing_payment_allocations bpa " +
                        "JOIN public.billing_payments bp ON bp.billing_payment_id = bpa.billing_payment_id " +
                        "JOIN public.billing_invoices bi ON bi.billing_invoice_id = bpa.billing_invoice_id " +
                        "JOIN public.billing_accounts ba ON ba.billing_account_id = bi.billing_account_id " +
                        "WHERE ba.company_id = :companyId AND UPPER(bpa.currency_code) = :currencyCode " +
                        "AND bi.source_type = 'branch_subscription' " +
                        "AND UPPER(bp.payment_source) <> 'COMPANY_BALANCE' " +
                        "AND UPPER(bp.status) = 'ALLOCATED' " +
                        "AND bp.created_at >= :fromTs AND bp.created_at < :toTs",
                params,
                BigDecimal.class
        );

        BigDecimal outstandingAmount = jdbc.queryForObject(
                "SELECT COALESCE(SUM(bi.due_amount), 0) " +
                        "FROM public.billing_invoices bi " +
                        "JOIN public.billing_accounts ba ON ba.billing_account_id = bi.billing_account_id " +
                        "WHERE ba.company_id = :companyId AND UPPER(bi.currency_code) = :currencyCode " +
                        "AND bi.source_type = 'branch_subscription' AND COALESCE(bi.due_amount, 0) > 0 " +
                        "AND LOWER(bi.status) NOT IN ('void','cancelled','refunded')",
                params,
                BigDecimal.class
        );

        BranchCounts branches = jdbc.queryForObject(
                "WITH latest_subscription AS (" +
                        " SELECT DISTINCT ON (bs.branch_id) bs.branch_id, bs.status, bs.current_period_end " +
                        " FROM public.branch_subscriptions bs " +
                        " JOIN public.billing_accounts ba ON ba.billing_account_id = bs.billing_account_id " +
                        " WHERE ba.company_id = :companyId " +
                        " ORDER BY bs.branch_id, bs.branch_subscription_id DESC" +
                        ") SELECT COUNT(*) AS total_branches, " +
                        "COUNT(*) FILTER (WHERE LOWER(COALESCE(ls.status, '')) = 'active' " +
                        "AND (ls.current_period_end IS NULL OR ls.current_period_end >= CURRENT_DATE)) AS active_branches, " +
                        "COUNT(*) FILTER (WHERE LOWER(COALESCE(ls.status, '')) = 'active' " +
                        "AND ls.current_period_end BETWEEN CURRENT_DATE AND CURRENT_DATE + 30) AS upcoming_renewals " +
                        "FROM public.\"Branch\" b LEFT JOIN latest_subscription ls ON ls.branch_id = b.\"branchId\" " +
                        "WHERE b.\"companyId\" = :companyId",
                params,
                (rs, rowNum) -> new BranchCounts(
                        rs.getInt("active_branches"),
                        rs.getInt("total_branches"),
                        rs.getInt("upcoming_renewals")
                )
        );

        Integer attentionItems = jdbc.queryForObject(
                "SELECT " +
                        "(SELECT COUNT(*) FROM public.billing_invoices bi " +
                        " JOIN public.billing_accounts ba ON ba.billing_account_id = bi.billing_account_id " +
                        " WHERE ba.company_id = :companyId AND bi.source_type = 'branch_subscription' " +
                        " AND COALESCE(bi.due_amount, 0) > 0 AND bi.due_at < NOW() " +
                        " AND LOWER(bi.status) NOT IN ('void','cancelled','refunded')) + " +
                        "(SELECT COUNT(*) FROM public.billing_payment_attempts pat " +
                        " JOIN public.billing_invoices pi ON pi.billing_invoice_id = pat.billing_invoice_id " +
                        " JOIN public.billing_accounts pba ON pba.billing_account_id = pi.billing_account_id " +
                        " WHERE pba.company_id = :companyId AND UPPER(pat.status) IN ('FAILED','EXPIRED','FAILED_FINAL','FAILED_UNCERTAIN'))",
                params,
                Integer.class
        );

        LedgerTotals safeLedger = ledger == null ? new LedgerTotals(zero(), zero(), zero()) : ledger;
        BranchCounts safeBranches = branches == null ? new BranchCounts(0, 0, 0) : branches;
        return new SummaryAmounts(
                safeLedger.settledTopUps(),
                safeLedger.totalCredits(),
                safeLedger.subscriptionDeductions(),
                money(directProviderPayments),
                money(outstandingAmount),
                safeBranches.activeBranches(),
                safeBranches.totalBranches(),
                safeBranches.upcomingRenewals(),
                attentionItems == null ? 0 : attentionItems
        );
    }

    public Page<LedgerItem> findLedger(int companyId,
                                       String currencyCode,
                                       Timestamp from,
                                       Timestamp toExclusive,
                                       String direction,
                                       String transactionType,
                                       Integer branchId,
                                       String search,
                                       int page,
                                       int size) {
        MapSqlParameterSource params = periodParams(companyId, currencyCode, from, toExclusive)
                .addValue("direction", direction)
                .addValue("transactionType", transactionType)
                .addValue("branchId", branchId)
                .addValue("search", like(search))
                .addValue("limit", size)
                .addValue("offset", (page - 1) * size);
        String context = ledgerContextSql();
        String where = " WHERE lc.company_id = :companyId AND UPPER(lc.currency_code) = :currencyCode " +
                "AND lc.created_at >= :fromTs AND lc.created_at < :toTs " +
                "AND (CAST(:direction AS TEXT) IS NULL OR lc.direction = CAST(:direction AS TEXT)) " +
                "AND (CAST(:transactionType AS TEXT) IS NULL OR lc.transaction_type = CAST(:transactionType AS TEXT)) " +
                "AND (CAST(:branchId AS INTEGER) IS NULL OR lc.branch_id = CAST(:branchId AS INTEGER)) " +
                "AND (CAST(:search AS TEXT) IS NULL OR lc.invoice_number ILIKE CAST(:search AS TEXT) " +
                "OR lc.reference_id ILIKE CAST(:search AS TEXT) OR lc.description ILIKE CAST(:search AS TEXT) " +
                "OR lc.branch_name ILIKE CAST(:search AS TEXT)) ";
        Long total = jdbc.queryForObject(context + "SELECT COUNT(*) FROM ledger_context lc" + where, params, Long.class);
        List<LedgerItem> items = jdbc.query(
                context + "SELECT * FROM ledger_context lc" + where +
                        "ORDER BY lc.created_at DESC, lc.ledger_id DESC LIMIT :limit OFFSET :offset",
                params,
                (rs, rowNum) -> new LedgerItem(
                        rs.getLong("ledger_id"),
                        rs.getTimestamp("created_at"),
                        rs.getString("transaction_type"),
                        rs.getString("direction"),
                        money(rs.getBigDecimal("amount")),
                        rs.getString("currency_code"),
                        money(rs.getBigDecimal("balance_before")),
                        money(rs.getBigDecimal("balance_after")),
                        (Integer) rs.getObject("branch_id"),
                        rs.getString("branch_name"),
                        (Long) rs.getObject("invoice_id"),
                        rs.getString("invoice_number"),
                        rs.getString("reference_type"),
                        rs.getString("reference_id"),
                        rs.getString("funding_source"),
                        rs.getString("description")
                )
        );
        return page(items, page, size, total);
    }

    public Page<PaymentItem> findPayments(int companyId,
                                          String currencyCode,
                                          Timestamp from,
                                          Timestamp toExclusive,
                                          String status,
                                          String kind,
                                          Integer branchId,
                                          String search,
                                          int page,
                                          int size) {
        MapSqlParameterSource params = periodParams(companyId, currencyCode, from, toExclusive)
                .addValue("status", status)
                .addValue("kind", kind)
                .addValue("branchId", branchId)
                .addValue("search", like(search))
                .addValue("limit", size)
                .addValue("offset", (page - 1) * size);
        String context = paymentContextSql();
        String where = " WHERE pc.company_id = :companyId AND UPPER(pc.currency_code) = :currencyCode " +
                "AND pc.attempted_at >= :fromTs AND pc.attempted_at < :toTs " +
                "AND (CAST(:status AS TEXT) IS NULL OR pc.status = CAST(:status AS TEXT)) " +
                "AND (CAST(:kind AS TEXT) IS NULL OR pc.payment_kind = CAST(:kind AS TEXT)) " +
                "AND (CAST(:branchId AS INTEGER) IS NULL OR pc.branch_id = CAST(:branchId AS INTEGER)) " +
                "AND (CAST(:search AS TEXT) IS NULL OR pc.invoice_number ILIKE CAST(:search AS TEXT) " +
                "OR pc.external_order_id ILIKE CAST(:search AS TEXT) " +
                "OR pc.external_payment_reference ILIKE CAST(:search AS TEXT) " +
                "OR pc.branch_name ILIKE CAST(:search AS TEXT)) ";
        Long total = jdbc.queryForObject(context + "SELECT COUNT(*) FROM payment_context pc" + where, params, Long.class);
        List<PaymentItem> items = jdbc.query(
                context + "SELECT * FROM payment_context pc" + where +
                        "ORDER BY pc.attempted_at DESC, pc.payment_attempt_id DESC LIMIT :limit OFFSET :offset",
                params,
                (rs, rowNum) -> new PaymentItem(
                        rs.getLong("payment_attempt_id"),
                        rs.getLong("invoice_id"),
                        rs.getString("invoice_number"),
                        rs.getString("payment_kind"),
                        (Integer) rs.getObject("branch_id"),
                        rs.getString("branch_name"),
                        rs.getString("provider_code"),
                        rs.getString("status"),
                        money(rs.getBigDecimal("requested_amount")),
                        money(rs.getBigDecimal("settled_amount")),
                        rs.getString("currency_code"),
                        rs.getString("external_order_id"),
                        rs.getString("external_payment_reference"),
                        rs.getString("invoice_status"),
                        rs.getString("reconciliation_status"),
                        rs.getString("failure_code"),
                        rs.getString("failure_message"),
                        rs.getTimestamp("attempted_at"),
                        rs.getTimestamp("completed_at")
                )
        );
        return page(items, page, size, total);
    }

    public Page<BranchUsageItem> findBranchUsage(int companyId,
                                                 String currencyCode,
                                                 String status,
                                                 String search,
                                                 int page,
                                                 int size) {
        MapSqlParameterSource params = baseParams(companyId, currencyCode)
                .addValue("status", status)
                .addValue("search", like(search))
                .addValue("limit", size)
                .addValue("offset", (page - 1) * size);
        String context = branchUsageContextSql();
        String where = " WHERE (CAST(:status AS TEXT) IS NULL " +
                "OR UPPER(COALESCE(bu.subscription_status, 'NONE')) = CAST(:status AS TEXT)) " +
                "AND (CAST(:search AS TEXT) IS NULL OR bu.branch_name ILIKE CAST(:search AS TEXT) " +
                "OR bu.price_code ILIKE CAST(:search AS TEXT) OR bu.package_name ILIKE CAST(:search AS TEXT) " +
                "OR bu.invoice_number ILIKE CAST(:search AS TEXT)) ";
        Long total = jdbc.queryForObject(context + "SELECT COUNT(*) FROM branch_usage bu" + where, params, Long.class);
        List<BranchUsageItem> items = jdbc.query(
                context + "SELECT * FROM branch_usage bu" + where +
                        "ORDER BY bu.branch_name ASC, bu.branch_id ASC LIMIT :limit OFFSET :offset",
                params,
                (rs, rowNum) -> new BranchUsageItem(
                        rs.getInt("branch_id"),
                        rs.getString("branch_name"),
                        (Long) rs.getObject("subscription_id"),
                        rs.getString("price_code"),
                        rs.getString("package_name"),
                        rs.getString("billing_interval"),
                        rs.getString("subscription_status"),
                        rs.getString("entitlement_status"),
                        rs.getObject("period_start", LocalDate.class),
                        rs.getObject("period_end", LocalDate.class),
                        (Long) rs.getObject("invoice_id"),
                        rs.getString("invoice_number"),
                        rs.getString("invoice_status"),
                        money(rs.getBigDecimal("invoice_total")),
                        money(rs.getBigDecimal("amount_paid")),
                        money(rs.getBigDecimal("amount_due")),
                        money(rs.getBigDecimal("balance_funded_amount")),
                        money(rs.getBigDecimal("provider_funded_amount")),
                        rs.getTimestamp("last_payment_at"),
                        rs.getObject("next_renewal_date", LocalDate.class)
                )
        );
        return page(items, page, size, total);
    }

    public boolean branchBelongsToCompany(int companyId, int branchId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM public.\"Branch\" WHERE \"companyId\" = :companyId AND \"branchId\" = :branchId",
                new MapSqlParameterSource().addValue("companyId", companyId).addValue("branchId", branchId),
                Integer.class
        );
        return count != null && count > 0;
    }

    private String ledgerContextSql() {
        return "WITH ledger_context AS (" +
                " SELECT bal.billing_account_ledger_id AS ledger_id, bal.company_id, bal.created_at, " +
                " bal.transaction_type, bal.direction, bal.amount, bal.currency_code, bal.balance_before, bal.balance_after, " +
                " " + BRANCH_ID_FROM_INVOICE + " AS branch_id, b.\"branchName\" AS branch_name, " +
                " bi.billing_invoice_id AS invoice_id, bi.invoice_number, bal.reference_type, bal.reference_id, " +
                " bal.funding_source, bal.description " +
                " FROM public.billing_account_ledger bal " +
                " LEFT JOIN public.billing_invoices bi ON bal.reference_type = 'billing_invoice' " +
                " AND bi.billing_invoice_id = CASE WHEN bal.reference_id ~ '^[0-9]+$' " +
                " THEN bal.reference_id::BIGINT ELSE NULL END " +
                " LEFT JOIN public.branch_subscriptions bs ON bi.source_type = 'branch_subscription' " +
                " AND bi.source_id = bs.branch_subscription_id::TEXT " +
                " LEFT JOIN public.\"Branch\" b ON b.\"branchId\" = " + BRANCH_ID_FROM_INVOICE +
                ") ";
    }

    private String paymentContextSql() {
        return "WITH payment_context AS (" +
                " SELECT pat.billing_payment_attempt_id AS payment_attempt_id, ba.company_id, " +
                " bi.billing_invoice_id AS invoice_id, bi.invoice_number, " +
                " CASE WHEN bi.source_type = 'balance_top_up' THEN 'TOP_UP' ELSE 'SUBSCRIPTION' END AS payment_kind, " +
                " " + BRANCH_ID_FROM_INVOICE + " AS branch_id, b.\"branchName\" AS branch_name, " +
                " UPPER(pat.provider_code) AS provider_code, UPPER(pat.status) AS status, " +
                " pat.requested_amount, COALESCE(settled.allocated_amount, 0) AS settled_amount, pat.currency_code, " +
                " pat.external_order_id, pat.external_payment_reference, UPPER(bi.status) AS invoice_status, " +
                " settled.reconciliation_status, pat.failure_code, pat.failure_message, pat.attempted_at, pat.completed_at " +
                " FROM public.billing_payment_attempts pat " +
                " JOIN public.billing_invoices bi ON bi.billing_invoice_id = pat.billing_invoice_id " +
                " JOIN public.billing_accounts ba ON ba.billing_account_id = bi.billing_account_id " +
                " LEFT JOIN public.branch_subscriptions bs ON bi.source_type = 'branch_subscription' " +
                " AND bi.source_id = bs.branch_subscription_id::TEXT " +
                " LEFT JOIN public.\"Branch\" b ON b.\"branchId\" = " + BRANCH_ID_FROM_INVOICE +
                " LEFT JOIN LATERAL (" +
                "   SELECT alloc.allocated_amount, UPPER(pay.reconciliation_status) AS reconciliation_status " +
                "   FROM public.billing_payments pay " +
                "   JOIN public.billing_payment_allocations alloc ON alloc.billing_payment_id = pay.billing_payment_id " +
                "   WHERE alloc.billing_invoice_id = bi.billing_invoice_id " +
                "   AND UPPER(COALESCE(pay.provider_code, '')) = UPPER(pat.provider_code) " +
                "   AND (pay.provider_reference = pat.external_payment_reference " +
                "        OR (UPPER(pat.status) = 'SUCCEEDED' AND pat.external_payment_reference IS NULL)) " +
                "   ORDER BY pay.billing_payment_id DESC LIMIT 1" +
                " ) settled ON TRUE " +
                " WHERE bi.source_type IN ('branch_subscription','balance_top_up')" +
                ") ";
    }

    private String branchUsageContextSql() {
        return "WITH branch_usage AS (" +
                " SELECT b.\"branchId\" AS branch_id, b.\"branchName\" AS branch_name, " +
                " sub.branch_subscription_id AS subscription_id, sub.price_code, " +
                " COALESCE(price.display_name, sub.price_code) AS package_name, sub.billing_interval, " +
                " UPPER(COALESCE(sub.status, 'NONE')) AS subscription_status, " +
                " UPPER(COALESCE(ent.to_state, sub.status, 'NONE')) AS entitlement_status, " +
                " sub.current_period_start AS period_start, sub.current_period_end AS period_end, " +
                " inv.billing_invoice_id AS invoice_id, inv.invoice_number, UPPER(COALESCE(inv.status, 'NONE')) AS invoice_status, " +
                " COALESCE(inv.total_amount, 0) AS invoice_total, COALESCE(inv.paid_amount, 0) AS amount_paid, " +
                " COALESCE(inv.due_amount, 0) AS amount_due, COALESCE(funding.balance_funded, 0) AS balance_funded_amount, " +
                " COALESCE(funding.provider_funded, 0) AS provider_funded_amount, funding.last_payment_at, " +
                " sub.current_period_end AS next_renewal_date " +
                " FROM public.\"Branch\" b " +
                " LEFT JOIN LATERAL (" +
                "   SELECT bs.* FROM public.branch_subscriptions bs " +
                "   JOIN public.billing_accounts sba ON sba.billing_account_id = bs.billing_account_id " +
                "   WHERE bs.branch_id = b.\"branchId\" AND sba.company_id = :companyId " +
                "   ORDER BY bs.branch_subscription_id DESC LIMIT 1" +
                " ) sub ON TRUE " +
                " LEFT JOIN public.billing_prices price ON price.price_code = sub.price_code " +
                " LEFT JOIN LATERAL (" +
                "   SELECT bi.* FROM public.billing_invoices bi " +
                "   WHERE bi.source_type = 'branch_subscription' AND bi.source_id = sub.branch_subscription_id::TEXT " +
                "   ORDER BY bi.billing_invoice_id DESC LIMIT 1" +
                " ) inv ON TRUE " +
                " LEFT JOIN LATERAL (" +
                "   SELECT COALESCE(SUM(CASE WHEN UPPER(bp.payment_source) = 'COMPANY_BALANCE' THEN a.allocated_amount ELSE 0 END), 0) AS balance_funded, " +
                "   COALESCE(SUM(CASE WHEN UPPER(bp.payment_source) <> 'COMPANY_BALANCE' THEN a.allocated_amount ELSE 0 END), 0) AS provider_funded, " +
                "   MAX(bp.created_at) AS last_payment_at " +
                "   FROM public.billing_payment_allocations a JOIN public.billing_payments bp ON bp.billing_payment_id = a.billing_payment_id " +
                "   WHERE a.billing_invoice_id = inv.billing_invoice_id AND UPPER(a.currency_code) = :currencyCode" +
                " ) funding ON TRUE " +
                " LEFT JOIN LATERAL (" +
                "   SELECT bee.to_state FROM public.billing_entitlement_events bee " +
                "   WHERE bee.branch_id = b.\"branchId\" ORDER BY bee.effective_at DESC, bee.billing_entitlement_event_id DESC LIMIT 1" +
                " ) ent ON TRUE " +
                " WHERE b.\"companyId\" = :companyId" +
                ") ";
    }

    private MapSqlParameterSource baseParams(int companyId, String currencyCode) {
        return new MapSqlParameterSource()
                .addValue("companyId", companyId)
                .addValue("currencyCode", currencyCode);
    }

    private MapSqlParameterSource periodParams(int companyId,
                                               String currencyCode,
                                               Timestamp from,
                                               Timestamp toExclusive) {
        return baseParams(companyId, currencyCode)
                .addValue("fromTs", from)
                .addValue("toTs", toExclusive);
    }

    private String like(String search) {
        return search == null || search.isBlank() ? null : "%" + search.trim() + "%";
    }

    private BigDecimal money(BigDecimal value) {
        return value == null ? zero() : value.setScale(2, java.math.RoundingMode.HALF_UP);
    }

    private BigDecimal zero() {
        return BigDecimal.ZERO.setScale(2, java.math.RoundingMode.HALF_UP);
    }

    private <T> Page<T> page(List<T> items, int page, int size, Long total) {
        long totalItems = total == null ? 0 : total;
        int totalPages = totalItems == 0 ? 0 : (int) ((totalItems + size - 1) / size);
        return new Page<>(items, page, size, totalItems, totalPages);
    }

    public record AccountSnapshot(String status, BigDecimal availableBalance) {
    }

    public record SummaryAmounts(
            BigDecimal settledTopUps,
            BigDecimal totalCredits,
            BigDecimal subscriptionDeductions,
            BigDecimal directProviderPayments,
            BigDecimal outstandingAmount,
            int activeBranches,
            int totalBranches,
            int upcomingRenewals,
            int attentionItems
    ) {
    }

    private record LedgerTotals(BigDecimal settledTopUps,
                                BigDecimal totalCredits,
                                BigDecimal subscriptionDeductions) {
    }

    private record BranchCounts(int activeBranches, int totalBranches, int upcomingRenewals) {
    }
}
