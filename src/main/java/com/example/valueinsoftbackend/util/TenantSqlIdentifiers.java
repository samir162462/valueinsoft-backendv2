package com.example.valueinsoftbackend.util;

import java.util.regex.Pattern;

public final class TenantSqlIdentifiers {

    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("[A-Za-z0-9_]+");

    private TenantSqlIdentifiers() {
    }

    public static String offerTable(int companyId) {
        return companySchema(companyId) + ".pos_offers";
    }

    public static String requireSchemaName(String schemaName) {
        requireIdentifier(schemaName, "schemaName");
        return schemaName;
    }

    public static String companySchema(int companyId) {
        requirePositive(companyId, "companyId");
        return "c_" + companyId;
    }

    public static String companySchema(long companyId) {
        requirePositive(companyId, "companyId");
        return "c_" + companyId;
    }

    // -------------------------------------------------------
    // Notification Center tenant objects
    // -------------------------------------------------------

    public static String notificationEventTable(long companyId) {
        return companySchema(companyId) + ".notification_event";
    }

    public static String notificationFanOutJobTable(long companyId) {
        return companySchema(companyId) + ".notification_fanout_job";
    }

    public static String notificationRecipientTable(long companyId) {
        return companySchema(companyId) + ".notification_recipient";
    }

    public static String notificationRecipientEventTable(long companyId) {
        return companySchema(companyId) + ".notification_recipient_event";
    }

    public static String notificationFeedChangeTable(long companyId) {
        return companySchema(companyId) + ".notification_feed_change";
    }

    public static String notificationRecipientAuditTable(long companyId) {
        return companySchema(companyId) + ".notification_recipient_audit";
    }

    public static String notificationFeedChangeSequence(long companyId) {
        return companySchema(companyId) + ".notification_feed_change_seq";
    }

    public static String expensesTable(int companyId, boolean isStatic) {
        return companySchema(companyId) + "." + (isStatic ? "\"ExpensesStatic\"" : "\"Expenses\"");
    }

    public static String expensesStaticHistoryTable(int companyId) {
        return companySchema(companyId) + ".\"ExpensesStaticHistory\"";
    }

    public static String inventoryTransactionsTable(int companyId, int branchId) {
        requirePositive(branchId, "branchId");
        return companySchema(companyId) + ".\"InventoryTransactions_" + branchId + "\"";
    }

    public static String orderTable(int companyId, int branchId) {
        requirePositive(branchId, "branchId");
        return companySchema(companyId) + ".\"PosOrder_" + branchId + "\"";
    }

    public static String posReceiptSequencesTable(int companyId) {
        return companySchema(companyId) + ".pos_receipt_sequences";
    }

    public static String orderDetailTable(int companyId, int branchId) {
        requirePositive(branchId, "branchId");
        return companySchema(companyId) + ".\"PosOrderDetail_" + branchId + "\"";
    }

    public static String productTable(int companyId, int branchId) {
        requirePositive(branchId, "branchId");
        return companySchema(companyId) + ".\"PosProduct_" + branchId + "\"";
    }

    public static String inventoryProductTable(int companyId) {
        return companySchema(companyId) + ".inventory_product";
    }

    public static String inventoryBranchProductTable(int companyId) {
        return companySchema(companyId) + ".inventory_branch_product";
    }

    public static String inventoryBranchProductTable(long companyId) {
        return companySchema(companyId) + ".inventory_branch_product";
    }

    public static String inventoryProductTable(long companyId) {
        return companySchema(companyId) + ".inventory_product";
    }

    public static String inventoryBranchStockBalanceTable(int companyId) {
        return companySchema(companyId) + ".inventory_branch_stock_balance";
    }

    public static String inventoryBranchStockBalanceTable(long companyId) {
        return companySchema(companyId) + ".inventory_branch_stock_balance";
    }

    public static String inventoryStockLedgerTable(int companyId) {
        return companySchema(companyId) + ".inventory_stock_ledger";
    }

    public static String inventoryStockLedgerTable(long companyId) {
        return companySchema(companyId) + ".inventory_stock_ledger";
    }

    public static String inventoryProductUnitTable(long companyId) {
        return companySchema(companyId) + ".inventory_product_unit";
    }

    public static String inventoryStockMovementTable(long companyId) {
        return companySchema(companyId) + ".inventory_stock_movement";
    }

    public static String inventoryOperationIdempotencyTable(long companyId) {
        return companySchema(companyId) + ".inventory_operation_idempotency";
    }

    public static String inventoryDocumentTable(long companyId) {
        return companySchema(companyId) + ".inventory_document";
    }

    public static String inventoryDocumentLineTable(long companyId) {
        return companySchema(companyId) + ".inventory_document_line";
    }

    public static String inventoryDocumentAttachmentTable(long companyId) {
        return companySchema(companyId) + ".inventory_document_attachment";
    }

    public static String inventoryDocumentApprovalTable(long companyId) {
        return companySchema(companyId) + ".inventory_document_approval";
    }

    public static String inventoryDocumentActivityTable(long companyId) {
        return companySchema(companyId) + ".inventory_document_activity";
    }

    public static String inventoryDocumentCommandTable(long companyId) {
        return companySchema(companyId) + ".inventory_document_command";
    }

    public static String inventoryDocumentNumberSequenceTable(long companyId) {
        return companySchema(companyId) + ".inventory_document_number_sequence";
    }

    public static String inventoryDocumentFinanceOutboxTable(long companyId) {
        return companySchema(companyId) + ".inventory_document_finance_outbox";
    }

    public static String inventoryProductDraftTable(long companyId) {
        return companySchema(companyId) + ".inventory_product_draft";
    }

    public static String inventoryProductDraftActivityTable(long companyId) {
        return companySchema(companyId) + ".inventory_product_draft_activity";
    }

    public static String inventoryProductDraftCommandTable(long companyId) {
        return companySchema(companyId) + ".inventory_product_draft_command";
    }

    public static String inventoryProductDraftIdentifierTable(long companyId) {
        return companySchema(companyId) + ".inventory_product_draft_identifier";
    }

    public static String inventoryDocumentProductDraftTable(long companyId) {
        return companySchema(companyId) + ".inventory_document_product_draft";
    }

    public static String inventoryProductDraftReceiptDetailTable(long companyId) {
        return companySchema(companyId) + ".inventory_product_draft_receipt_detail";
    }

    public static String inventoryProductDraftSerialTable(long companyId) {
        return companySchema(companyId) + ".inventory_product_draft_serial";
    }

    public static String inventoryProductDraftImportItemTable(long companyId) {
        return companySchema(companyId) + ".inventory_product_draft_import_item";
    }

    public static String inventoryImportBatchTable(int companyId) {
        return companySchema(companyId) + ".inventory_import_batch";
    }

    public static String inventoryImportRowTable(int companyId) {
        return companySchema(companyId) + ".inventory_import_row";
    }

    public static String inventoryImportErrorTable(int companyId) {
        return companySchema(companyId) + ".inventory_import_error";
    }

    public static String inventoryImportAuditLogTable(int companyId) {
        return companySchema(companyId) + ".inventory_import_audit_log";
    }

    public static String inventoryLegacyProductMappingTable(int companyId) {
        return companySchema(companyId) + ".inventory_legacy_product_mapping";
    }

    public static String inventoryProductTemplateTable(int companyId) {
        return companySchema(companyId) + ".inventory_product_template";
    }

    public static String inventoryPricingPolicyTable(long companyId) {
        return companySchema(companyId) + ".inventory_pricing_policy";
    }

    public static String inventoryDynamicPricingPolicyTable(long companyId) {
        return companySchema(companyId) + ".inventory_dynamic_pricing_policy";
    }

    public static String inventoryProductPriceHistoryTable(long companyId) {
        return companySchema(companyId) + ".inventory_product_price_history";
    }

    public static String inventoryPricingMetricsDailyTable(long companyId) {
        return companySchema(companyId) + ".inventory_product_pricing_metrics_daily";
    }

    public static String inventoryPriceRecommendationRunTable(long companyId) {
        return companySchema(companyId) + ".inventory_price_recommendation_run";
    }

    public static String inventoryPriceRecommendationItemTable(long companyId) {
        return companySchema(companyId) + ".inventory_price_recommendation_item";
    }

    public static String inventoryPriceAdjustmentBatchTable(long companyId) {
        return companySchema(companyId) + ".inventory_price_adjustment_batch";
    }

    public static String inventoryPriceAdjustmentItemTable(long companyId) {
        return companySchema(companyId) + ".inventory_price_adjustment_item";
    }

    public static String inventoryPricingAuditLogTable(long companyId) {
        return companySchema(companyId) + ".inventory_pricing_audit_log";
    }

    public static String inventoryFxProductImpactTable(long companyId) {
        return companySchema(companyId) + ".inventory_fx_product_impact";
    }

    public static String inventoryAttributeDefinitionTable(int companyId) {
        return companySchema(companyId) + ".inventory_attribute_definition";
    }

    public static String inventoryTemplateAttributeTable(int companyId) {
        return companySchema(companyId) + ".inventory_template_attribute";
    }

    /** Read-only bindings for the catalog and product commands. Keep published snapshots immutable. */
    public static String inventoryTemplateAttributeReadSource(int companyId) {
        return """
                (SELECT template_id, attribute_id, display_order, is_required, group_key, default_value_jsonb
                   FROM %1$s
                 UNION ALL
                 SELECT t.template_id, a.attribute_id, CASE a.attribute_key WHEN 'color' THEN 21 ELSE 22 END,
                        false, 'identity', NULL::jsonb
                   FROM %2$s t
                   JOIN %3$s a USING (business_line_key)
                  WHERE t.template_key IN ('mobile_device', 'mobile_accessory')
                    AND to_jsonb(t)->>'publication_state' = 'PUBLISHED'
                    AND a.attribute_key IN ('color', 'size') AND a.data_type = 'TEXT'
                    AND NOT EXISTS (
                        SELECT 1 FROM %1$s b JOIN %3$s prior USING (attribute_id)
                         WHERE b.template_id = t.template_id
                           AND replace(lower(prior.attribute_key), 'colour', 'color') = a.attribute_key
                    ))
                """.formatted(inventoryTemplateAttributeTable(companyId), inventoryProductTemplateTable(companyId),
                inventoryAttributeDefinitionTable(companyId));
    }

    public static String inventoryProductAttributeValueTable(int companyId) {
        return companySchema(companyId) + ".inventory_product_attribute_value";
    }

    public static String inventoryUnitTemplateAuditTable(long companyId) {
        return companySchema(companyId) + ".inventory_unit_template_audit";
    }

    public static String inventoryBrandTable(int companyId) {
        return companySchema(companyId) + ".inventory_brand";
    }

    public static String inventoryTagTable(int companyId) {
        return companySchema(companyId) + ".inventory_tag";
    }

    public static String inventoryProductTagTable(int companyId) {
        return companySchema(companyId) + ".inventory_product_tag";
    }

    public static String inventoryProductUomOptionTable(int companyId) {
        return companySchema(companyId) + ".inventory_product_uom_option";
    }

    public static String inventoryUomUnitTable(int companyId) {
        return companySchema(companyId) + ".inventory_uom_unit";
    }

    public static String inventoryProductBarcodeTable(int companyId) {
        return companySchema(companyId) + ".inventory_product_barcode";
    }

    public static String inventoryProductAttachmentTable(int companyId) {
        return companySchema(companyId) + ".inventory_product_attachment";
    }

    public static String inventoryProductRelationTable(int companyId) {
        return companySchema(companyId) + ".inventory_product_relation";
    }

    public static String inventoryProductComponentTable(int companyId) {
        return companySchema(companyId) + ".inventory_product_component";
    }

    public static String inventoryCatalogAuditTable(int companyId) {
        return companySchema(companyId) + ".inventory_catalog_audit";
    }

    public static String shiftPeriodTable(int companyId) {
        return companySchema(companyId) + ".\"PosShiftPeriod\"";
    }

    public static String shiftEventTable(int companyId) {
        return companySchema(companyId) + ".shift_event";
    }

    public static String shiftCashMovementTable(int companyId) {
        return companySchema(companyId) + ".shift_cash_movement";
    }

    public static String supplierReceiptsTable(int companyId) {
        return companySchema(companyId) + ".\"supplierReciepts\"";
    }

    public static String supplierBoughtProductTable(int companyId) {
        return companySchema(companyId) + ".\"SupplierBProduct\"";
    }

    public static String damagedListTable(int companyId) {
        return companySchema(companyId) + ".\"DamagedList\"";
    }

    public static String fixAreaTable(int companyId) {
        return companySchema(companyId) + ".\"FixArea\"";
    }

    public static String clientTable(int companyId) {
        return companySchema(companyId) + ".\"Client\"";
    }

    public static String clientReceiptsTable(int companyId) {
        return companySchema(companyId) + ".\"ClientReceipts\"";
    }

    public static String arOpenItemTable(int companyId) {
        return companySchema(companyId) + ".ar_open_item";
    }

    public static String arReceiptAllocationTable(int companyId) {
        return companySchema(companyId) + ".ar_receipt_allocation";
    }

    public static String arSupplierReceiptTable(int companyId) {
        return companySchema(companyId) + ".ar_supplier_receipt";
    }

    public static String arSupplierReceiptAllocationTable(int companyId) {
        return companySchema(companyId) + ".ar_supplier_receipt_allocation";
    }

    public static String arCreditNoteTable(int companyId) {
        return companySchema(companyId) + ".ar_credit_note";
    }

    public static String apOpenItemTable(int companyId) {
        return companySchema(companyId) + ".ap_open_item";
    }

    public static String apPaymentAllocationTable(int companyId) {
        return companySchema(companyId) + ".ap_payment_allocation";
    }

    public static String apDebitNoteTable(int companyId) {
        return companySchema(companyId) + ".ap_debit_note";
    }

    public static String openItemsOpeningImportRunTable(int companyId) {
        return companySchema(companyId) + ".openitems_opening_import_run";
    }

    public static String clientTradeInReceiptTable(int companyId) {
        return companySchema(companyId) + ".client_tradein_receipt";
    }

    public static String clientTradeInPaymentTable(int companyId) {
        return companySchema(companyId) + ".client_tradein_payment";
    }

    public static String clientTradeInPaymentAllocationTable(int companyId) {
        return companySchema(companyId) + ".client_tradein_payment_allocation";
    }

    public static String inventoryUnitConditionAuditTable(int companyId) {
        return companySchema(companyId) + ".inventory_unit_condition_audit";
    }

    public static String loyaltyProgramConfigTable(int companyId) {
        return companySchema(companyId) + ".loyalty_program_config";
    }

    public static String loyaltyAccountTable(int companyId) {
        return companySchema(companyId) + ".loyalty_account";
    }

    public static String loyaltyLedgerTable(int companyId) {
        return companySchema(companyId) + ".loyalty_ledger";
    }

    public static String loyaltyRewardTable(int companyId) {
        return companySchema(companyId) + ".loyalty_reward";
    }

    public static String loyaltyRedemptionTable(int companyId) {
        return companySchema(companyId) + ".loyalty_redemption";
    }

    public static String userTable(int companyId) {
        return companySchema(companyId) + ".\"users\"";
    }

    public static String categoryJsonTable(int companyId) {
        return companySchema(companyId) + ".\"PosCateJson\"";
    }

    public static String mainMajorTable(int companyId) {
        return companySchema(companyId) + ".\"MainMajor\"";
    }

    public static String companyAnalysisTable(int companyId) {
        return companySchema(companyId) + ".\"CompanyAnalysis\"";
    }

    public static String hrEmployeeTable(int companyId) {
        return companySchema(companyId) + ".hr_employee";
    }

    public static String hrShiftTable(int companyId) {
        return companySchema(companyId) + ".hr_shift";
    }

    public static String hrEmployeeShiftTable(int companyId) {
        return companySchema(companyId) + ".hr_employee_shift";
    }

    public static String hrAttendanceLogTable(int companyId) {
        return companySchema(companyId) + ".hr_attendance_log";
    }

    public static String hrAttendanceDayTable(int companyId) {
        return companySchema(companyId) + ".hr_attendance_day";
    }

    public static String hrLeaveRequestTable(int companyId) {
        return companySchema(companyId) + ".hr_leave_request";
    }

    public static String supplierTable(int companyId, int branchId) {
        requirePositive(branchId, "branchId");
        return companySchema(companyId) + ".supplier_" + branchId;
    }

    // -------------------------------------------------------
    // Payroll module tables
    // -------------------------------------------------------

    public static String payrollSettingsTable(int companyId) {
        return companySchema(companyId) + ".payroll_settings";
    }

    public static String payrollAllowanceTypeTable(int companyId) {
        return companySchema(companyId) + ".payroll_allowance_type";
    }

    public static String payrollDeductionTypeTable(int companyId) {
        return companySchema(companyId) + ".payroll_deduction_type";
    }

    public static String payrollSalaryProfileTable(int companyId) {
        return companySchema(companyId) + ".payroll_salary_profile";
    }

    public static String payrollSalaryComponentTable(int companyId) {
        return companySchema(companyId) + ".payroll_salary_component";
    }

    public static String payrollAdjustmentTable(int companyId) {
        return companySchema(companyId) + ".payroll_adjustment";
    }

    public static String payrollRunTable(int companyId) {
        return companySchema(companyId) + ".payroll_run";
    }

    public static String payrollRunLineTable(int companyId) {
        return companySchema(companyId) + ".payroll_run_line";
    }

    public static String payrollRunLineComponentTable(int companyId) {
        return companySchema(companyId) + ".payroll_run_line_component";
    }

    public static String payrollRunAttendanceDayTable(int companyId) {
        return companySchema(companyId) + ".payroll_run_attendance_day";
    }

    public static String payrollPaymentTable(int companyId) {
        return companySchema(companyId) + ".payroll_payment";
    }

    public static String payrollPaymentLineTable(int companyId) {
        return companySchema(companyId) + ".payroll_payment_line";
    }

    public static String payrollAuditLogTable(int companyId) {
        return companySchema(companyId) + ".payroll_audit_log";
    }

    // -------------------------------------------------------
    // POS Offline Sync tables (tenant schema)
    // -------------------------------------------------------

    public static String posDeviceTable(long companyId) {
        return companySchema(companyId) + ".pos_device";
    }

    public static String posSyncBatchTable(long companyId) {
        return companySchema(companyId) + ".pos_sync_batch";
    }

    public static String posOfflineOrderImportTable(long companyId) {
        return companySchema(companyId) + ".pos_offline_order_import";
    }

    public static String posIdempotencyKeyTable(long companyId) {
        return companySchema(companyId) + ".pos_idempotency_key";
    }

    public static String posOfflineOrderErrorTable(long companyId) {
        return companySchema(companyId) + ".pos_offline_order_error";
    }

    public static String posBootstrapVersionTable(long companyId) {
        return companySchema(companyId) + ".pos_bootstrap_version";
    }

    public static String posDeviceSessionTable(long companyId) {
        return companySchema(companyId) + ".pos_device_session";
    }

    public static String posSyncAuditLogTable(long companyId) {
        return companySchema(companyId) + ".pos_sync_audit_log";
    }

    /**
     * @deprecated Public offline sync tables are compatibility artifacts from V74/V75.
     * Runtime offline sync code must use tenant-scoped methods with companyId.
     */
    @Deprecated(forRemoval = false)
    public static String posDeviceTable() {
        return "public.pos_device";
    }

    /**
     * @deprecated Public offline sync tables are compatibility artifacts from V74/V75.
     * Runtime offline sync code must use tenant-scoped methods with companyId.
     */
    @Deprecated(forRemoval = false)
    public static String posSyncBatchTable() {
        return "public.pos_sync_batch";
    }

    /**
     * @deprecated Public offline sync tables are compatibility artifacts from V74/V75.
     * Runtime offline sync code must use tenant-scoped methods with companyId.
     */
    @Deprecated(forRemoval = false)
    public static String posOfflineOrderImportTable() {
        return "public.pos_offline_order_import";
    }

    /**
     * @deprecated Public offline sync tables are compatibility artifacts from V74/V75.
     * Runtime offline sync code must use tenant-scoped methods with companyId.
     */
    @Deprecated(forRemoval = false)
    public static String posIdempotencyKeyTable() {
        return "public.pos_idempotency_key";
    }

    /**
     * @deprecated Public offline sync tables are compatibility artifacts from V74/V75.
     * Runtime offline sync code must use tenant-scoped methods with companyId.
     */
    @Deprecated(forRemoval = false)
    public static String posOfflineOrderErrorTable() {
        return "public.pos_offline_order_error";
    }

    /**
     * @deprecated Public offline sync tables are compatibility artifacts from V74/V75.
     * Runtime offline sync code must use tenant-scoped methods with companyId.
     */
    @Deprecated(forRemoval = false)
    public static String posBootstrapVersionTable() {
        return "public.pos_bootstrap_version";
    }

    /**
     * @deprecated Public offline sync tables are compatibility artifacts from V74/V75.
     * Runtime offline sync code must use tenant-scoped methods with companyId.
     */
    @Deprecated(forRemoval = false)
    public static String posDeviceSessionTable() {
        return "public.pos_device_session";
    }

    /**
     * @deprecated Public offline sync tables are compatibility artifacts from V74/V75.
     * Runtime offline sync code must use tenant-scoped methods with companyId.
     */
    @Deprecated(forRemoval = false)
    public static String posSyncAuditLogTable() {
        return "public.pos_sync_audit_log";
    }

    // -------------------------------------------------------

    public static void requirePositive(int value, String fieldName) {
        if (value <= 0) {
            throw new IllegalArgumentException(fieldName + " must be positive");
        }
    }

    public static void requirePositive(long value, String fieldName) {
        if (value <= 0) {
            throw new IllegalArgumentException(fieldName + " must be positive");
        }
    }

    public static void requireIdentifier(String value, String fieldName) {
        if (value == null || !SAFE_IDENTIFIER.matcher(value).matches()) {
            throw new IllegalArgumentException(fieldName + " contains unsupported characters");
        }
    }
}
