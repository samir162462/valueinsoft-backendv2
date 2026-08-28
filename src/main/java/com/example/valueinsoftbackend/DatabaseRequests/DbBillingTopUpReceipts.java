package com.example.valueinsoftbackend.DatabaseRequests;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

@Repository
public class DbBillingTopUpReceipts {

    private final NamedParameterJdbcTemplate jdbc;

    public DbBillingTopUpReceipts(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public ReceiptSnapshot findByIdempotencyKey(int companyId, String idempotencyKey) {
        List<ReceiptSnapshot> rows = jdbc.query(
                selectSql() + " WHERE company_id = :companyId AND idempotency_key = :idempotencyKey",
                new MapSqlParameterSource()
                        .addValue("companyId", companyId)
                        .addValue("idempotencyKey", idempotencyKey),
                (rs, rowNum) -> snapshot(rs)
        );
        return rows.isEmpty() ? null : rows.get(0);
    }

    public ReceiptSnapshot findById(long receiptId) {
        List<ReceiptSnapshot> rows = jdbc.query(
                selectSql() + " WHERE billing_top_up_receipt_id = :receiptId",
                new MapSqlParameterSource().addValue("receiptId", receiptId),
                (rs, rowNum) -> snapshot(rs)
        );
        return rows.isEmpty() ? null : rows.get(0);
    }

    public ReceiptSnapshot lockById(long receiptId) {
        List<ReceiptSnapshot> rows = jdbc.query(
                selectSql() + " WHERE billing_top_up_receipt_id = :receiptId FOR UPDATE",
                new MapSqlParameterSource().addValue("receiptId", receiptId),
                (rs, rowNum) -> snapshot(rs)
        );
        return rows.isEmpty() ? null : rows.get(0);
    }

    public boolean fileHashExists(String fileSha256) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM public.billing_top_up_receipts " +
                        "WHERE file_sha256 = :fileSha256",
                new MapSqlParameterSource()
                        .addValue("fileSha256", fileSha256),
                Integer.class
        );
        return count != null && count > 0;
    }

    public boolean bankReferenceExists(String bankReference) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM public.billing_top_up_receipts " +
                        "WHERE LOWER(bank_reference) = LOWER(:bankReference)",
                new MapSqlParameterSource().addValue("bankReference", bankReference),
                Integer.class
        );
        return count != null && count > 0;
    }

    public ReceiptReviewPage findForReview(String reconciliationStatus,
                                           Integer companyId,
                                           int limit,
                                           int offset) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("limit", limit)
                .addValue("offset", offset);
        if (reconciliationStatus != null) {
            where.append(" AND UPPER(r.reconciliation_status) = :status");
            params.addValue("status", reconciliationStatus);
        }
        if (companyId != null) {
            where.append(" AND r.company_id = :companyId");
            params.addValue("companyId", companyId);
        }

        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM public.billing_top_up_receipts r" + where,
                params,
                Long.class
        );
        List<ReceiptReviewItem> items = jdbc.query(
                "SELECT r.billing_top_up_receipt_id, r.company_id, c.\"companyName\", " +
                        "r.branch_id, b.\"branchName\", r.billing_invoice_id, r.expected_amount, " +
                        "r.extracted_amount, r.verified_amount, r.currency_code, r.ocr_status, " +
                        "r.ocr_confidence, r.receipt_reference, r.bank_reference, r.reconciliation_status, " +
                        "r.file_name, r.file_content_type, r.note, r.submitted_by, r.submitted_at, " +
                        "r.reconciled_by, r.reconciled_at, r.reconciliation_note, r.billing_account_ledger_id " +
                        "FROM public.billing_top_up_receipts r " +
                        "JOIN public.\"Company\" c ON c.id = r.company_id " +
                        "JOIN public.\"Branch\" b ON b.\"branchId\" = r.branch_id" + where +
                        " ORDER BY CASE WHEN r.reconciliation_status = 'PENDING' THEN 0 ELSE 1 END, " +
                        "r.submitted_at ASC, r.billing_top_up_receipt_id ASC LIMIT :limit OFFSET :offset",
                params,
                (rs, rowNum) -> new ReceiptReviewItem(
                        rs.getLong("billing_top_up_receipt_id"),
                        rs.getInt("company_id"),
                        rs.getString("companyName"),
                        rs.getInt("branch_id"),
                        rs.getString("branchName"),
                        rs.getLong("billing_invoice_id"),
                        rs.getBigDecimal("expected_amount"),
                        rs.getBigDecimal("extracted_amount"),
                        rs.getBigDecimal("verified_amount"),
                        rs.getString("currency_code"),
                        rs.getString("ocr_status"),
                        rs.getBigDecimal("ocr_confidence"),
                        rs.getString("receipt_reference"),
                        rs.getString("bank_reference"),
                        rs.getString("reconciliation_status"),
                        rs.getString("file_name"),
                        rs.getString("file_content_type"),
                        rs.getString("note"),
                        rs.getString("submitted_by"),
                        rs.getTimestamp("submitted_at").toInstant(),
                        rs.getString("reconciled_by"),
                        rs.getTimestamp("reconciled_at") == null ? null : rs.getTimestamp("reconciled_at").toInstant(),
                        rs.getString("reconciliation_note"),
                        rs.getObject("billing_account_ledger_id", Long.class)
                )
        );
        return new ReceiptReviewPage(items, total == null ? 0L : total);
    }

    public ReceiptSnapshot approve(long receiptId,
                                   BigDecimal verifiedAmount,
                                   String bankReference,
                                   long billingPaymentId,
                                   long billingPaymentAllocationId,
                                   long billingAccountLedgerId,
                                   String actorName,
                                   String note) {
        int updated = jdbc.update(
                "UPDATE public.billing_top_up_receipts SET reconciliation_status = 'APPROVED', " +
                        "verified_amount = :verifiedAmount, bank_reference = :bankReference, " +
                        "billing_payment_id = :billingPaymentId, billing_payment_allocation_id = :allocationId, " +
                        "billing_account_ledger_id = :ledgerId, reconciled_by = :actorName, reconciled_at = NOW(), " +
                        "reconciliation_note = :note, reconciliation_version = reconciliation_version + 1, updated_at = NOW() " +
                        "WHERE billing_top_up_receipt_id = :receiptId AND reconciliation_status = 'PENDING'",
                new MapSqlParameterSource()
                        .addValue("receiptId", receiptId)
                        .addValue("verifiedAmount", verifiedAmount)
                        .addValue("bankReference", bankReference)
                        .addValue("billingPaymentId", billingPaymentId)
                        .addValue("allocationId", billingPaymentAllocationId)
                        .addValue("ledgerId", billingAccountLedgerId)
                        .addValue("actorName", actorName)
                        .addValue("note", note)
        );
        return updated == 0 ? null : findById(receiptId);
    }

    public ReceiptSnapshot reject(long receiptId, String actorName, String note) {
        int updated = jdbc.update(
                "UPDATE public.billing_top_up_receipts SET reconciliation_status = 'REJECTED', " +
                        "reconciled_by = :actorName, reconciled_at = NOW(), reconciliation_note = :note, " +
                        "reconciliation_version = reconciliation_version + 1, updated_at = NOW() " +
                        "WHERE billing_top_up_receipt_id = :receiptId AND reconciliation_status = 'PENDING'",
                new MapSqlParameterSource()
                        .addValue("receiptId", receiptId)
                        .addValue("actorName", actorName)
                        .addValue("note", note)
        );
        return updated == 0 ? null : findById(receiptId);
    }

    public ReceiptSnapshot create(CreateReceipt command) {
        return jdbc.queryForObject(
                "INSERT INTO public.billing_top_up_receipts (" +
                        "company_id, branch_id, billing_account_id, billing_invoice_id, billing_payment_attempt_id, " +
                        "expected_amount, extracted_amount, currency_code, ocr_status, ocr_confidence, ocr_engine, " +
                        "receipt_reference, file_key, file_name, file_content_type, file_size, file_sha256, " +
                        "idempotency_key, note, submitted_by) VALUES (" +
                        ":companyId, :branchId, :billingAccountId, :billingInvoiceId, :billingPaymentAttemptId, " +
                        ":expectedAmount, :extractedAmount, :currencyCode, :ocrStatus, :ocrConfidence, :ocrEngine, " +
                        ":receiptReference, :fileKey, :fileName, :fileContentType, :fileSize, :fileSha256, " +
                        ":idempotencyKey, :note, :submittedBy) RETURNING *",
                new MapSqlParameterSource()
                        .addValue("companyId", command.companyId())
                        .addValue("branchId", command.branchId())
                        .addValue("billingAccountId", command.billingAccountId())
                        .addValue("billingInvoiceId", command.billingInvoiceId())
                        .addValue("billingPaymentAttemptId", command.billingPaymentAttemptId())
                        .addValue("expectedAmount", command.expectedAmount())
                        .addValue("extractedAmount", command.extractedAmount())
                        .addValue("currencyCode", command.currencyCode())
                        .addValue("ocrStatus", command.ocrStatus())
                        .addValue("ocrConfidence", command.ocrConfidence())
                        .addValue("ocrEngine", command.ocrEngine())
                        .addValue("receiptReference", command.receiptReference())
                        .addValue("fileKey", command.fileKey())
                        .addValue("fileName", command.fileName())
                        .addValue("fileContentType", command.fileContentType())
                        .addValue("fileSize", command.fileSize())
                        .addValue("fileSha256", command.fileSha256())
                        .addValue("idempotencyKey", command.idempotencyKey())
                        .addValue("note", command.note())
                        .addValue("submittedBy", command.submittedBy()),
                (rs, rowNum) -> snapshot(rs)
        );
    }

    private String selectSql() {
        return "SELECT * FROM public.billing_top_up_receipts";
    }

    private ReceiptSnapshot snapshot(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new ReceiptSnapshot(
                rs.getLong("billing_top_up_receipt_id"),
                rs.getInt("company_id"),
                rs.getInt("branch_id"),
                rs.getLong("billing_account_id"),
                rs.getLong("billing_invoice_id"),
                rs.getLong("billing_payment_attempt_id"),
                rs.getBigDecimal("expected_amount"),
                rs.getBigDecimal("extracted_amount"),
                rs.getString("currency_code"),
                rs.getString("ocr_status"),
                rs.getBigDecimal("ocr_confidence"),
                rs.getString("receipt_reference"),
                rs.getString("reconciliation_status"),
                rs.getString("file_key"),
                rs.getString("file_sha256"),
                rs.getBigDecimal("verified_amount"),
                rs.getString("bank_reference"),
                rs.getObject("billing_payment_id", Long.class),
                rs.getObject("billing_payment_allocation_id", Long.class),
                rs.getObject("billing_account_ledger_id", Long.class),
                rs.getString("reconciled_by"),
                rs.getTimestamp("reconciled_at") == null ? null : rs.getTimestamp("reconciled_at").toInstant(),
                rs.getString("reconciliation_note"),
                rs.getTimestamp("submitted_at").toInstant()
        );
    }

    public record CreateReceipt(
            int companyId,
            int branchId,
            long billingAccountId,
            long billingInvoiceId,
            long billingPaymentAttemptId,
            BigDecimal expectedAmount,
            BigDecimal extractedAmount,
            String currencyCode,
            String ocrStatus,
            BigDecimal ocrConfidence,
            String ocrEngine,
            String receiptReference,
            String fileKey,
            String fileName,
            String fileContentType,
            long fileSize,
            String fileSha256,
            String idempotencyKey,
            String note,
            String submittedBy
    ) {
    }

    public record ReceiptSnapshot(
            long receiptId,
            int companyId,
            int branchId,
            long billingAccountId,
            long billingInvoiceId,
            long billingPaymentAttemptId,
            BigDecimal expectedAmount,
            BigDecimal extractedAmount,
            String currencyCode,
            String ocrStatus,
            BigDecimal ocrConfidence,
            String receiptReference,
            String reconciliationStatus,
            String fileKey,
            String fileSha256,
            BigDecimal verifiedAmount,
            String bankReference,
            Long billingPaymentId,
            Long billingPaymentAllocationId,
            Long billingAccountLedgerId,
            String reconciledBy,
            Instant reconciledAt,
            String reconciliationNote,
            Instant submittedAt
    ) {
    }

    public record ReceiptReviewItem(
            long receiptId,
            int companyId,
            String companyName,
            int branchId,
            String branchName,
            long billingInvoiceId,
            BigDecimal expectedAmount,
            BigDecimal extractedAmount,
            BigDecimal verifiedAmount,
            String currencyCode,
            String ocrStatus,
            BigDecimal ocrConfidence,
            String receiptReference,
            String bankReference,
            String reconciliationStatus,
            String fileName,
            String fileContentType,
            String note,
            String submittedBy,
            Instant submittedAt,
            String reconciledBy,
            Instant reconciledAt,
            String reconciliationNote,
            Long billingAccountLedgerId
    ) {
    }

    public record ReceiptReviewPage(List<ReceiptReviewItem> items, long totalItems) {
    }
}
