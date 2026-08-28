package com.example.valueinsoftbackend.Configuration;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

class FlywayMigrationInventoryTest {

    @Test
    void supplierAndExpenseFoundationIsFlywayOwnedAndBackfillsExistingTenants() throws Exception {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V220__supplier_expense_flyway_ownership.sql"
        );

        assertTrue(migration.exists(), "Missing supplier/expense ownership migration resource");
        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toLowerCase();
        assertTrue(sql.contains("ensure_supplier_lifecycle_for_branch"));
        assertTrue(sql.contains("ensure_expense_foundation_for_tenant"));
        assertTrue(sql.contains("set local lock_timeout = '3s'"));
        assertTrue(sql.contains("normalizedsuppliername"));
        assertTrue(sql.contains("expensesstatichistory"));
        assertTrue(sql.contains("provision_branch_legacy_tables_v214"));
        assertTrue(sql.contains("complete_new_company_tenant_provisioning_v215"));
        assertTrue(sql.contains("from public.\"branch\""));
        assertTrue(sql.contains("from public.\"company\""));
        assertFalse(sql.contains("owner to postgres"));
    }

    @Test
    void branchOnboardingProgressMigrationIsBranchScopedAndConstrained() throws Exception {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V219__branch_onboarding_progress.sql"
        );

        assertTrue(migration.exists(), "Missing branch onboarding progress migration resource");
        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toLowerCase();
        assertTrue(sql.contains("branch_onboarding_progress"));
        assertTrue(sql.contains("primary key (company_id, branch_id, step_key)"));
        assertTrue(sql.contains("on delete cascade"));
        assertTrue(sql.contains("'suppliers', 'inventory', 'team', 'launch'"));
        assertTrue(sql.contains("'pending', 'skipped', 'completed'"));
    }

    @Test
    void standardFiscalCalendarFallbackIsSafeAndEndsAtYearEnd() throws Exception {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V218__standard_fiscal_calendar_fallback.sql"
        );

        assertTrue(migration.exists(), "Missing standard fiscal-calendar fallback migration resource");
        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toLowerCase();
        assertTrue(sql.contains("ensure_standard_finance_fiscal_period"));
        assertTrue(sql.contains("pg_advisory_xact_lock"));
        assertTrue(sql.contains("make_date(extract(year from target_posting_date)::integer, 12, 31)"));
        assertTrue(sql.contains("status in ('open', 'soft_locked')"));
        assertTrue(sql.contains("status <> 'archived'"));
        assertTrue(sql.contains("from public.\"company\" company"),
                "Existing companies without calendars must be backfilled by Flyway");
    }

    @Test
    void onboardingPaymentStatusMigrationMatchesApplicationLifecycle() throws Exception {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V217__extend_onboarding_payment_statuses.sql"
        );

        assertTrue(migration.exists(), "Missing onboarding payment-status migration resource");
        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toLowerCase();
        assertTrue(sql.contains("drop constraint if exists chk_onboarding_states_status"));
        assertTrue(sql.contains("'awaiting_payment'"));
        assertTrue(sql.contains("'completed'"));
        assertTrue(sql.contains("validate constraint chk_onboarding_states_status"));
    }

    @Test
    void readyOnboardingMigrationSeedsWorkshopAndMobileDefaultsWithoutProducts() throws Exception {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V216__workshop_mobile_ready_onboarding_defaults.sql"
        );

        assertTrue(migration.exists(), "Missing workshop/mobile ready-onboarding migration resource");
        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toLowerCase();
        assertTrue(sql.contains("workshop_retail_service"));
        assertTrue(sql.contains("'auto', 'auto_part'"));
        assertTrue(sql.contains("mobile_spare_part"));
        assertTrue(sql.contains("config_version = 'v2'"));
        assertFalse(sql.contains("insert into public.inventory_product (") || sql.contains("insert into %i.inventory_product ("),
                "Ready-onboarding defaults must not create live inventory products");
    }

    @Test
    void newCompanyProvisioningMigrationOwnsAllPostLegacyTenantModulesAndVerification() throws Exception {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V215__complete_new_company_tenant_provisioning.sql"
        );

        assertTrue(migration.exists(), "Missing new-company tenant provisioning migration resource");
        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toLowerCase();
        assertTrue(sql.contains("complete_new_company_tenant_provisioning"));
        assertTrue(sql.contains("finalize_new_company_defaults"));
        assertTrue(sql.contains("ensure_hr_payroll_foundation_for_tenant"));
        assertTrue(sql.contains("create_offline_sync_tables_for_tenant"));
        assertTrue(sql.contains("create_inventory_pricing_engine_tables_for_tenant"));
        assertTrue(sql.contains("ensure_inventory_import_current_for_tenant"));
        assertTrue(sql.contains("create_inventory_product_import_tables_for_tenant"));
        assertTrue(sql.contains("inventory_import_audit_log"));
        assertTrue(sql.contains("original_file_key"));
        assertTrue(sql.contains("ensure_loyalty_for_tenant"));
        assertTrue(sql.contains("'inventory_import_batch'"));
        assertTrue(sql.contains("'loyalty_program_config'"));
        assertTrue(sql.contains("ensure_inventory_product_draft_approval_for_tenant"));
        assertTrue(sql.contains("company_tenant_schema_version"));
        assertFalse(sql.contains("where schema_name ~ '^c_"),
                "The new-company migration must not mutate every existing tenant schema");
    }

    @Test
    void branchCreationLifecycleMigrationOwnsRetryAndProvisioningInvariants() throws Exception {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V214__harden_branch_creation_lifecycle.sql"
        );

        assertTrue(migration.exists(), "Missing branch creation lifecycle migration resource");
        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toLowerCase();
        assertTrue(sql.contains("creationrequestid"));
        assertTrue(sql.contains("pg_advisory_xact_lock"));
        assertTrue(sql.contains("provision_branch_legacy_tables"));
        assertTrue(sql.contains("add_offline_sync_columns_to_table"));
        assertTrue(sql.contains("create_pos_receipt_sequences_tables_for_tenant"));
    }

    @Test
    void configurationMigrationSetExistsThroughV36() {
        String[] migrations = {
                "db/migration/V6__configuration_platform_auth_foundation.sql",
                "db/migration/V7__configuration_platform_auth_foundation_seed.sql",
                "db/migration/V8__configuration_commercial_template_foundation.sql",
                "db/migration/V9__configuration_commercial_template_foundation_seed.sql",
                "db/migration/V10__configuration_tenant_state_foundation.sql",
                "db/migration/V11__configuration_tenant_state_bootstrap.sql",
                "db/migration/V12__configuration_scope_aware_assignments.sql",
                "db/migration/V13__configuration_capability_expansion_seed.sql",
                "db/migration/V14__configuration_inventory_capability_expansion_seed.sql",
                "db/migration/V15__configuration_pos_sale_capability_expansion_seed.sql",
                "db/migration/V16__configuration_pos_shift_capability_expansion_seed.sql",
                "db/migration/V17__configuration_inventory_repair_capability_expansion_seed.sql",
                "db/migration/V18__configuration_management_portal_branch_manager_grants.sql",
                "db/migration/V19__platform_admin_foundation.sql",
                "db/migration/V20__platform_admin_capability_seed.sql",
                "db/migration/V21__platform_admin_alert_acknowledgment_foundation.sql",
                "db/migration/V22__platform_admin_alert_scope_and_notification_outbox.sql",
                "db/migration/V23__platform_admin_default_user_seed.sql",
                "db/migration/V24__billing_core_foundation.sql",
                "db/migration/V25__package_plan_pricing_admin_fields.sql",
                "db/migration/V26__package_plan_feature_catalog_seed.sql",
                "db/migration/V27__package_plan_feature_policy_defaults.sql",
                "db/migration/V28__business_package_category_catalog.sql",
                "db/migration/V29__business_package_category_catalog_seed.sql",
                "db/migration/V30__inventory_company_catalog_foundation.sql",
                "db/migration/V31__inventory_legacy_transaction_fk_cleanup.sql",
                "db/migration/V32__inventory_legacy_product_mapping.sql",
                "db/migration/V33__inventory_template_attribute_foundation.sql",
                "db/migration/V34__inventory_move_modern_runtime_to_tenant_schema.sql",
                "db/migration/V35__inventory_pricing_and_uom_foundation.sql",
                "db/migration/V36__inventory_ledger_compatibility_metadata.sql"
        };

        for (String migration : migrations) {
            assertTrue(
                    new ClassPathResource(migration).exists(),
                    "Missing required migration resource: " + migration
            );
        }
    }

    @Test
    void financeFoundationMigrationExistsAndAvoidsFloatingPointMoneyTypes() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V49__finance_fiscal_calendar_and_accounts.sql"
        );

        assertTrue(migration.exists(), "Missing finance foundation migration resource");

        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toUpperCase();

        assertTrue(sql.contains("FINANCE_FISCAL_YEAR"));
        assertTrue(sql.contains("FINANCE_FISCAL_PERIOD"));
        assertTrue(sql.contains("FINANCE_ACCOUNT"));
        assertTrue(sql.contains("FINANCE_ACCOUNT_MAPPING"));
        assertTrue(sql.contains("FINANCE_TAX_CODE"));
        assertFalse(sql.contains(" FLOAT"), "Finance migrations must not use FLOAT for monetary values");
        assertFalse(sql.contains(" REAL"), "Finance migrations must not use REAL for monetary values");
    }

    @Test
    void financeJournalCoreMigrationExistsAndUsesDecimalMoneyTypes() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V50__finance_journal_core.sql"
        );

        assertTrue(migration.exists(), "Missing finance journal core migration resource");

        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toUpperCase();

        assertTrue(sql.contains("FINANCE_JOURNAL_SEQUENCE"));
        assertTrue(sql.contains("FINANCE_POSTING_BATCH"));
        assertTrue(sql.contains("FINANCE_JOURNAL_ENTRY"));
        assertTrue(sql.contains("FINANCE_POSTING_REQUEST"));
        assertTrue(sql.contains("FINANCE_JOURNAL_LINE"));
        assertTrue(sql.contains("FINANCE_TAX_LINE"));
        assertTrue(sql.contains("DECIMAL(19,4)"), "Journal core must use DECIMAL(19,4) for money");
        assertTrue(sql.contains("DECIMAL(19,8)"), "Journal core must use DECIMAL(19,8) for exchange rates");
        assertFalse(sql.contains(" FLOAT"), "Finance migrations must not use FLOAT for monetary values");
        assertFalse(sql.contains(" REAL"), "Finance migrations must not use REAL for monetary values");
    }

    @Test
    void financeReportingCloseAuditMigrationExistsAndUsesDecimalMoneyTypes() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V51__finance_reporting_reconciliation_close_audit.sql"
        );

        assertTrue(migration.exists(), "Missing finance reporting/reconciliation/close/audit migration resource");

        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toUpperCase();

        assertTrue(sql.contains("FINANCE_ACCOUNT_BALANCE"));
        assertTrue(sql.contains("FINANCE_TRIAL_BALANCE_SNAPSHOT"));
        assertTrue(sql.contains("FINANCE_RECONCILIATION_RUN"));
        assertTrue(sql.contains("FINANCE_RECONCILIATION_ITEM"));
        assertTrue(sql.contains("FINANCE_PERIOD_CLOSE_RUN"));
        assertTrue(sql.contains("FINANCE_AUDIT_EVENT"));
        assertTrue(sql.contains("DECIMAL(19,4)"), "Finance reporting/close migration must use DECIMAL(19,4) for money");
        assertFalse(sql.contains(" FLOAT"), "Finance migrations must not use FLOAT for monetary values");
        assertFalse(sql.contains(" REAL"), "Finance migrations must not use REAL for monetary values");
    }

    @Test
    void financeTrialBalanceSnapshotMetadataMigrationExistsAndAvoidsFloatingPointMoneyTypes() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V52__finance_trial_balance_snapshot_metadata.sql"
        );

        assertTrue(migration.exists(), "Missing finance trial balance snapshot metadata migration resource");

        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toUpperCase();

        assertTrue(sql.contains("FINANCE_TRIAL_BALANCE_SNAPSHOT"));
        assertTrue(sql.contains("CURRENCY_CODE"));
        assertTrue(sql.contains("BALANCE_ROW_COUNT"));
        assertFalse(sql.contains(" FLOAT"), "Finance migrations must not use FLOAT for monetary values");
        assertFalse(sql.contains(" REAL"), "Finance migrations must not use REAL for monetary values");
    }

    @Test
    void financePostingRequestOrchestrationMigrationExistsAndAvoidsFloatingPointMoneyTypes() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V53__finance_posting_request_orchestration_metadata.sql"
        );

        assertTrue(migration.exists(), "Missing finance posting request orchestration migration resource");

        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toUpperCase();

        assertTrue(sql.contains("FINANCE_POSTING_REQUEST"));
        assertTrue(sql.contains("POSTING_DATE"));
        assertTrue(sql.contains("FISCAL_PERIOD_ID"));
        assertTrue(sql.contains("REQUEST_PAYLOAD"));
        assertFalse(sql.contains(" FLOAT"), "Finance migrations must not use FLOAT for monetary values");
        assertFalse(sql.contains(" REAL"), "Finance migrations must not use REAL for monetary values");
    }

    @Test
    void financeReconciliationSourceItemsMigrationExistsAndAvoidsFloatingPointMoneyTypes() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V54__finance_reconciliation_source_items.sql"
        );

        assertTrue(migration.exists(), "Missing finance reconciliation source items migration resource");

        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toUpperCase();

        assertTrue(sql.contains("FINANCE_RECONCILIATION_SOURCE_ITEM"));
        assertTrue(sql.contains("FINANCE_RECONCILIATION_ITEM"));
        assertTrue(sql.contains("RECONCILIATION_SOURCE_ITEM_ID"));
        assertTrue(sql.contains("DECIMAL(19,4)"), "Reconciliation source items must use DECIMAL(19,4) for money");
        assertFalse(sql.contains(" FLOAT"), "Finance migrations must not use FLOAT for monetary values");
        assertFalse(sql.contains(" REAL"), "Finance migrations must not use REAL for monetary values");
    }

    @Test
    void inventoryDynamicPricingFoundationMigrationExistsAndUsesDecimalMoneyTypes() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V101__inventory_dynamic_pricing_foundation.sql"
        );

        assertTrue(migration.exists(), "Missing inventory dynamic pricing foundation migration resource");

        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toUpperCase();

        assertTrue(sql.contains("CREATE_INVENTORY_PRICING_ENGINE_TABLES_FOR_TENANT"));
        assertTrue(sql.contains("INVENTORY_DYNAMIC_PRICING_POLICY"));
        assertTrue(sql.contains("INVENTORY_PRODUCT_PRICE_HISTORY"));
        assertTrue(sql.contains("INVENTORY_PRICE_RECOMMENDATION_RUN"));
        assertTrue(sql.contains("INVENTORY_PRICE_RECOMMENDATION_ITEM"));
        assertTrue(sql.contains("INVENTORY_PRICE_ADJUSTMENT_BATCH"));
        assertTrue(sql.contains("INVENTORY_PRICE_ADJUSTMENT_ITEM"));
        assertTrue(sql.contains("INVENTORY_PRICING_AUDIT_LOG"));
        assertTrue(sql.contains("INVENTORY.PRICING.VIEW"));
        assertTrue(sql.contains("NUMERIC(19,4)"), "Dynamic pricing monetary columns must use NUMERIC(19,4)");
        assertFalse(sql.contains(" FLOAT"), "Dynamic pricing migrations must not use FLOAT for monetary values");
        assertFalse(sql.contains(" REAL"), "Dynamic pricing migrations must not use REAL for monetary values");
    }

    @Test
    void inventoryProductReceiptIdempotencyMigrationExists() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V110__inventory_product_receipt_idempotency.sql"
        );

        assertTrue(migration.exists(), "Missing inventory product receipt idempotency migration resource");

        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toUpperCase();

        assertTrue(sql.contains("INVENTORY_OPERATION_IDEMPOTENCY"));
        assertTrue(sql.contains("IDEMPOTENCY_KEY"));
        assertTrue(sql.contains("REQUEST_HASH"));
        assertTrue(sql.contains("RESPONSE_PAYLOAD JSONB"));
        assertTrue(sql.contains("UNIQUE INDEX"));
        assertTrue(sql.contains("INVENTORY_STOCK_LEDGER"));
    }

    @Test
    void billingBalanceFirstFoundationMigrationExistsAndUsesAllocationModel() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V113__billing_balance_first_foundation.sql"
        );

        assertTrue(migration.exists(), "Missing billing balance-first foundation migration resource");

        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toUpperCase();
        String billingPaymentsDefinition = sql.substring(
                sql.indexOf("CREATE TABLE IF NOT EXISTS PUBLIC.BILLING_PAYMENTS"),
                sql.indexOf("CREATE INDEX IF NOT EXISTS IDX_BILLING_PAYMENTS_COMPANY_SOURCE_CREATED")
        );

        assertTrue(sql.contains("BILLING_ACCOUNT_LEDGER"));
        assertTrue(sql.contains("BILLING_PAYMENTS"));
        assertTrue(sql.contains("BILLING_PAYMENT_ALLOCATIONS"));
        assertTrue(sql.contains("BILLING_PROVIDER_CHECKOUT_OUTBOX"));
        assertTrue(sql.contains("UQ_BILLING_ACCOUNTS_COMPANY_CURRENCY"));
        assertTrue(sql.contains("AVAILABLE_BALANCE NUMERIC(12, 2)"));
        assertTrue(sql.contains("PAID_AMOUNT NUMERIC(12, 2)"));
        assertTrue(sql.contains("CHECKOUT_PENDING"));
        assertTrue(sql.contains("FUNDING_SOURCE"));
        assertTrue(sql.contains("CREDIT_REASON"));
        assertTrue(sql.contains("UX_BILLING_PAYMENT_ATTEMPTS_ACTIVE_INVOICE_PROVIDER"));
        assertFalse(
                billingPaymentsDefinition.contains("BILLING_INVOICE_ID"),
                "billing_payments must not directly link to invoices; allocations are the source of truth"
        );
        assertFalse(sql.contains(" FLOAT"), "Billing balance-first migration must not use FLOAT for money");
        assertFalse(sql.contains(" REAL"), "Billing balance-first migration must not use REAL for money");
    }

    @Test
    void billingBalanceFinanceMappingMigrationExists() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V114__billing_balance_finance_mapping.sql"
        );

        assertTrue(migration.exists(), "Missing billing balance finance mapping migration resource");

        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toUpperCase();
        assertTrue(sql.contains("PAYMENT.CUSTOMER_DEPOSITS"));
        assertTrue(sql.contains("FINANCE_ACCOUNT_MAPPING"));
        assertTrue(sql.contains("ACCOUNT_CODE = '2300'"));
        assertTrue(sql.contains("NOT EXISTS"));
    }

    @Test
    void billingBalancePlatformCapabilityMigrationExists() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V115__billing_balance_platform_capabilities.sql"
        );

        assertTrue(migration.exists(), "Missing billing balance platform capability migration resource");

        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toUpperCase();
        assertTrue(sql.contains("PLATFORM.BILLING.BALANCE.WRITE"));
        assertTrue(sql.contains("SUPPORTADMIN"));
        assertTrue(sql.contains("ROLE_GRANTS"));
    }

    @Test
    void billingReconciliationAndRefundsMigrationExists() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V118__billing_reconciliation_and_refunds.sql"
        );

        assertTrue(migration.exists(), "Missing billing reconciliation and refunds migration resource");

        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toUpperCase();
        assertTrue(sql.contains("PROVIDER_GROSS_AMOUNT NUMERIC(12, 2)"));
        assertTrue(sql.contains("PROVIDER_FEE_AMOUNT NUMERIC(12, 2)"));
        assertTrue(sql.contains("PROVIDER_NET_AMOUNT NUMERIC(12, 2)"));
        assertTrue(sql.contains("SETTLEMENT_DESTINATION"));
        assertTrue(sql.contains("RECONCILIATION_STATUS"));
        assertFalse(sql.contains(" FLOAT"), "Billing reconciliation migration must not use FLOAT for money");
        assertFalse(sql.contains(" REAL"), "Billing reconciliation migration must not use REAL for money");
    }

    @Test
    void legacyBillingSubscriptionRetirementMigrationExists() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V119__retire_legacy_billing_subscription_artifacts.sql"
        );

        assertTrue(migration.exists(), "Missing legacy billing subscription retirement migration resource");

        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toUpperCase();
        assertTrue(sql.contains("DROP TABLE IF EXISTS PUBLIC.\"COMPANYSUBSCRIPTION\""));
        assertTrue(sql.contains("DROP COLUMN IF EXISTS LEGACY_SUBSCRIPTION_ID"));
    }

    @Test
    void billingCheckoutOutboxRepairMigrationExists() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V120__repair_billing_checkout_outbox.sql"
        );

        assertTrue(migration.exists(), "Missing billing checkout outbox repair migration resource");

        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toUpperCase();
        assertTrue(sql.contains("BILLING_PROVIDER_CHECKOUT_OUTBOX"));
        assertTrue(sql.contains("ADD COLUMN IF NOT EXISTS COMPANY_ID"));
        assertTrue(sql.contains("ADD COLUMN IF NOT EXISTS CHECKOUT_REFERENCE"));
        assertTrue(sql.contains("CREATE TABLE IF NOT EXISTS PUBLIC.BILLING_PROVIDER_CHECKOUT_OUTBOX"));
        assertTrue(sql.contains("TRG_BILLING_PROVIDER_CHECKOUT_OUTBOX_SET_UPDATED_AT"));
        assertFalse(sql.contains(" FLOAT"), "Billing checkout outbox repair migration must not use FLOAT for money");
        assertFalse(sql.contains(" REAL"), "Billing checkout outbox repair migration must not use REAL for money");
    }

    @Test
    void billingBalanceFirstSchemaRepairMigrationExists() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V121__repair_billing_balance_first_schema.sql"
        );

        assertTrue(migration.exists(), "Missing billing balance-first schema repair migration resource");

        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toUpperCase();
        assertTrue(sql.contains("ADD COLUMN IF NOT EXISTS AVAILABLE_BALANCE"));
        assertTrue(sql.contains("ADD COLUMN IF NOT EXISTS PAID_AMOUNT"));
        assertTrue(sql.contains("CREATE TABLE IF NOT EXISTS PUBLIC.BILLING_ACCOUNT_LEDGER"));
        assertTrue(sql.contains("CREATE TABLE IF NOT EXISTS PUBLIC.BILLING_PAYMENTS"));
        assertTrue(sql.contains("CREATE TABLE IF NOT EXISTS PUBLIC.BILLING_PAYMENT_ALLOCATIONS"));
        assertTrue(sql.contains("PROVIDER_GROSS_AMOUNT NUMERIC(12, 2)"));
        assertFalse(sql.contains(" FLOAT"), "Billing balance-first schema repair migration must not use FLOAT for money");
        assertFalse(sql.contains(" REAL"), "Billing balance-first schema repair migration must not use REAL for money");
    }

    @Test
    void tenantInventoryProductBusinessLineRepairMigrationExists() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V122__repair_tenant_inventory_product_business_line_columns.sql"
        );

        assertTrue(migration.exists(), "Missing tenant inventory product business-line repair migration resource");

        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toUpperCase();
        assertTrue(sql.contains("ADD COLUMN IF NOT EXISTS BUSINESS_LINE_KEY"));
        assertTrue(sql.contains("ADD COLUMN IF NOT EXISTS TEMPLATE_KEY"));
        assertTrue(sql.contains("Nspname ~ '^c_[0-9]+$'".toUpperCase()));
        assertTrue(sql.contains("TO_REGCLASS(FORMAT('%I.INVENTORY_PRODUCT'"));
        assertTrue(sql.contains("CREATE INDEX IF NOT EXISTS"));
    }

    @Test
    void serializedInventoryImeiLuhnConstraintMigrationExists() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V137__serialized_inventory_imei_luhn_constraints.sql"
        );

        assertTrue(migration.exists(), "Missing serialized inventory IMEI Luhn constraint migration resource");

        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toUpperCase();

        assertTrue(sql.contains("VLS_IS_VALID_IMEI"));
        assertTrue(sql.contains("INVENTORY_PRODUCT_UNIT_IMEI_LUHN_CK"));
        assertTrue(sql.contains("INVENTORY_PRODUCT_UNIT_CANONICAL_IDENTIFIER_CK"));
        assertTrue(sql.contains("NOT VALID"));
    }

    @Test
    void billingCreditExpenseFinanceMappingMigrationExists() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V116__billing_credit_expense_finance_mapping.sql"
        );

        assertTrue(migration.exists(), "Missing billing credit expense finance mapping migration resource");

        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8).toUpperCase();
        assertTrue(sql.contains("BILLING CREDITS EXPENSE"));
        assertTrue(sql.contains("PAYMENT.BILLING_CREDIT_EXPENSE"));
        assertTrue(sql.contains("ACCOUNT_CODE = '6600'"));
        assertTrue(sql.contains("FINANCE_ACCOUNT_MAPPING"));
        assertTrue(sql.contains("NOT EXISTS"));
    }

    @Test
    void serializedUnitTemplateOverrideMigrationUsesQuotedCompanyTable() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V190__serialized_unit_template_overrides.sql"
        );

        assertTrue(migration.exists(), "Missing serialized unit template override migration resource");

        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(sql.contains("FROM public.\"Company\""),
                "Tenant discovery must use PostgreSQL's case-sensitive public.\"Company\" table");
        assertFalse(sql.contains("FROM public.company"),
                "Lowercase public.company does not exist in the production schema");
        assertTrue(sql.contains("template_key_override"));
        assertTrue(sql.contains("inventory_unit_template_audit"));
    }

    @Test
    void reportingSemanticLayerUsesCalendarDateArithmeticForTimestampDueDates() throws IOException {
        ClassPathResource migration = new ClassPathResource(
                "db/migration/V196__reporting_semantic_layer_views.sql"
        );

        assertTrue(migration.exists(), "Missing reporting semantic-layer migration resource");

        String sql = new String(migration.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(sql.contains("GREATEST(0, CURRENT_DATE - i.due_date::date)::int AS days_overdue"));
        assertTrue(sql.contains("WHEN CURRENT_DATE <= i.due_date::date"));
        assertTrue(sql.contains("WHEN CURRENT_DATE - i.due_date::date <= 30"));
        assertTrue(sql.contains("WHEN CURRENT_DATE - i.due_date::date <= 60"));
        assertTrue(sql.contains("WHEN CURRENT_DATE - i.due_date::date <= 90"));
        assertFalse(sql.contains("GREATEST(0, (CURRENT_DATE - i.due_date))"),
                "Subtracting a TIMESTAMP due date produces an interval that cannot be compared with integer zero");
    }
}
