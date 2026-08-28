package com.example.valueinsoftbackend.reporting;

import java.sql.Statement;

/**
 * Creates a tenant schema containing every table the report definitions read.
 *
 * <h2>Why this duplicates DDL</h2>
 * Most of these tables are still provisioned by Java string DDL in
 * {@code DbCompany} / {@code DbBranch} rather than by Flyway — that is the
 * Phase 0.0c backlog item in the reporting master plan. A plain JDBC test
 * cannot call those, so the structure is mirrored here.
 *
 * <p>Each block names the source it mirrors. When 0.0c lands, this class
 * should be deleted and replaced by a call to the real {@code ensure_*}
 * functions — that is the whole point of moving the DDL. Until then, a
 * mismatch between this fixture and production is itself a bug worth
 * catching, and the drift detector from V194 is what catches it in the field.
 *
 * <h2>Structure only, no rows</h2>
 * These tests verify that every report definition compiles to valid SQL
 * against real columns. That needs correct structure, not data, so the fixture
 * seeds nothing and the tests execute with LIMIT 0. It keeps the suite fast
 * and keeps the failure message unambiguous: if a report fails here, the
 * definition is wrong, not the data.
 */
final class ReportingTenantFixture {

    private ReportingTenantFixture() {
    }

    static final int COMPANY_ID = 880042;
    static final String SCHEMA = "c_" + COMPANY_ID;
    static final int BRANCH_A = 501;
    static final int BRANCH_B = 502;

    /**
     * Builds the whole tenant: legacy tables, modern tables, then the
     * reporting semantic layer and fact tables on top.
     */
    static void create(Statement s) throws Exception {
        s.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        s.execute("CREATE SCHEMA " + SCHEMA);

        // A Company row is required: ensure_* functions and the fact
        // watermark both key off it.
        s.execute("""
                INSERT INTO public."Company" (id, "companyName")
                VALUES (%d, 'Reporting Fixture Co')
                ON CONFLICT (id) DO NOTHING
                """.formatted(COMPANY_ID));

        createBranchTable(s);
        createBranchShardedTables(s, BRANCH_A);
        createBranchShardedTables(s, BRANCH_B);
        createCompanyLevelLegacyTables(s);
        createModernInventoryTables(s);
        createOpenItemTables(s);

        s.execute("SELECT public.ensure_reporting_views_for_tenant('" + SCHEMA + "', " + COMPANY_ID + ")");
        s.execute("SELECT public.ensure_reporting_facts_for_tenant('" + SCHEMA + "', " + COMPANY_ID + ")");
    }

    static void drop(Statement s) throws Exception {
        s.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        s.execute("DELETE FROM public.rpt_fact_watermark WHERE company_id = " + COMPANY_ID);
        s.execute("DELETE FROM public.\"Company\" WHERE id = " + COMPANY_ID);
    }

    /** Mirrors DbCompany.SQLBranch. */
    private static void createBranchTable(Statement s) throws Exception {
        s.execute("""
                CREATE TABLE %s."Branch" (
                    "branchId" INTEGER PRIMARY KEY,
                    "branchName" VARCHAR(25) NOT NULL,
                    "branchLocation" VARCHAR(30),
                    "companyId" INTEGER NOT NULL,
                    "branchEstTime" TIMESTAMP(3)
                )
                """.formatted(SCHEMA));
        s.execute("""
                INSERT INTO %s."Branch" ("branchId","branchName","companyId")
                VALUES (%d,'A',%d), (%d,'B',%d)
                """.formatted(SCHEMA, BRANCH_A, COMPANY_ID, BRANCH_B, COMPANY_ID));
    }

    /** Mirrors DbBranch.createPosProductTable / createOrderTable / createOrderDetailsTable / createSupplierTable / createTransactionTable. */
    private static void createBranchShardedTables(Statement s, int branchId) throws Exception {
        s.execute("""
                CREATE TABLE %s."PosProduct_%d" (
                    "productId" SERIAL PRIMARY KEY,
                    "productName" VARCHAR(30),
                    "buyingDay" TIMESTAMP,
                    "activationPeriod" INTEGER,
                    "rPrice" INTEGER,
                    "lPrice" INTEGER,
                    "bPrice" INTEGER,
                    "companyName" VARCHAR(30),
                    type VARCHAR(15),
                    "ownerName" VARCHAR(20),
                    serial VARCHAR(35),
                    "desc" VARCHAR(60),
                    "batteryLife" INTEGER,
                    "ownerPhone" VARCHAR(14),
                    "ownerNI" VARCHAR(18),
                    quantity INTEGER,
                    "pState" VARCHAR(10),
                    "supplierId" INTEGER,
                    "major" VARCHAR(30),
                    "imgFile" TEXT
                )
                """.formatted(SCHEMA, branchId));

        s.execute("""
                CREATE TABLE %s."PosOrder_%d" (
                    "orderId" SERIAL PRIMARY KEY,
                    "orderTime" TIMESTAMP NOT NULL,
                    "clientName" VARCHAR,
                    "orderType" VARCHAR(10),
                    "orderDiscount" INTEGER,
                    "orderTotal" INTEGER,
                    "salesUser" VARCHAR,
                    "clientId" INTEGER,
                    "orderIncome" INTEGER,
                    "orderBouncedBack" INTEGER,
                    "shift_id" INTEGER,
                    "receipt_number" VARCHAR(14),
                    "idempotency_key" VARCHAR(255)
                )
                """.formatted(SCHEMA, branchId));

        s.execute("""
                CREATE TABLE %s."PosOrderDetail_%d" (
                    "orderDetailsId" SERIAL PRIMARY KEY,
                    "itemId" INTEGER,
                    "itemName" VARCHAR,
                    "quantity" INTEGER,
                    "price" INTEGER,
                    "total" INTEGER,
                    "orderId" INTEGER,
                    "productId" INTEGER,
                    "bouncedBack" INTEGER
                )
                """.formatted(SCHEMA, branchId));

        s.execute("""
                CREATE TABLE %s.supplier_%d (
                    "supplierId" SERIAL PRIMARY KEY,
                    "SupplierName" VARCHAR NOT NULL,
                    "supplierPhone1" VARCHAR(14),
                    "supplierPhone2" VARCHAR(14),
                    "SupplierLocation" VARCHAR,
                    "suplierMajor" VARCHAR(20),
                    "supplierRemainig" INTEGER DEFAULT 0,
                    "supplierTotalSales" INTEGER DEFAULT 0,
                    payment_terms_days INTEGER NOT NULL DEFAULT 0,
                    "supplierStatus" VARCHAR(32) NOT NULL DEFAULT 'active',
                    "archivedAt" TIMESTAMP NULL,
                    "archivedBy" INTEGER NULL,
                    "archiveReason" VARCHAR(500) NULL,
                    "normalizedSupplierName" VARCHAR(255),
                    "normalizedSupplierPhone1" VARCHAR(64)
                )
                """.formatted(SCHEMA, branchId));

        s.execute("""
                CREATE TABLE %s."InventoryTransactions_%d" (
                    "transId" SERIAL PRIMARY KEY,
                    "productId" INTEGER,
                    "userName" VARCHAR(15),
                    "supplierId" INTEGER,
                    "transactionType" VARCHAR(15),
                    "NumItems" INTEGER,
                    "transTotal" INTEGER,
                    "payType" VARCHAR,
                    "time" TIMESTAMP,
                    "RemainingAmount" INTEGER
                )
                """.formatted(SCHEMA, branchId));
    }

    /** Mirrors DbCompany: Client, PosShiftPeriod, shift_cash_movement, DamagedList, Expenses. */
    private static void createCompanyLevelLegacyTables(Statement s) throws Exception {
        s.execute("""
                CREATE TABLE %s."Client" (
                    c_id SERIAL PRIMARY KEY,
                    "clientName" VARCHAR,
                    "clientPhone" VARCHAR,
                    gender VARCHAR,
                    description VARCHAR,
                    "branchId" INTEGER,
                    "registeredTime" TIMESTAMP
                )
                """.formatted(SCHEMA));

        s.execute("""
                CREATE TABLE %s."PosShiftPeriod" (
                    "PosSOID" SERIAL PRIMARY KEY,
                    "ShiftStartTime" TIMESTAMP,
                    "ShiftEndTime" TIMESTAMP,
                    "branchId" INTEGER
                )
                """.formatted(SCHEMA));

        s.execute("""
                CREATE TABLE %s.shift_cash_movement (
                    movement_id BIGSERIAL PRIMARY KEY,
                    shift_id INTEGER NOT NULL,
                    branch_id INTEGER NOT NULL,
                    movement_type VARCHAR(30) NOT NULL,
                    amount NUMERIC(14,2) NOT NULL,
                    actor_user_id VARCHAR(120),
                    reference_type VARCHAR(60),
                    reference_id VARCHAR(120),
                    note VARCHAR(500),
                    client_id INTEGER,
                    associated_user_id VARCHAR,
                    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
                )
                """.formatted(SCHEMA));

        s.execute("""
                CREATE TABLE %s."DamagedList" (
                    "DId" SERIAL PRIMARY KEY,
                    "ProductId" INTEGER NOT NULL,
                    "ProductName" VARCHAR NOT NULL,
                    "Time" TIMESTAMP NOT NULL,
                    "Reason" VARCHAR(15),
                    "Damaged by" VARCHAR,
                    "Cashier user" VARCHAR,
                    "AmountTP" INTEGER,
                    "Paid" BOOLEAN,
                    "branchId" INTEGER,
                    quantity INTEGER
                )
                """.formatted(SCHEMA));

        // amount is `money` in production — the definitions cast it ::numeric,
        // and this fixture must keep that type or the cast goes untested.
        s.execute("""
                CREATE TABLE %s."Expenses" (
                    "eId" SERIAL PRIMARY KEY,
                    type VARCHAR(20),
                    amount MONEY,
                    "time" TIMESTAMP,
                    "branchId" INTEGER,
                    "user" VARCHAR(25),
                    name VARCHAR(50),
                    period VARCHAR(20)
                )
                """.formatted(SCHEMA));
    }

    /** Mirrors V34 (inventory_product, balances, ledger) and V97/V152 (units). */
    private static void createModernInventoryTables(Statement s) throws Exception {
        s.execute("""
                CREATE TABLE %s.inventory_product (
                    product_id BIGSERIAL PRIMARY KEY,
                    product_name VARCHAR(30) NOT NULL,
                    buying_day TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    activation_period INTEGER NOT NULL DEFAULT 0,
                    retail_price INTEGER NOT NULL DEFAULT 0,
                    lowest_price INTEGER NOT NULL DEFAULT 0,
                    buying_price INTEGER NOT NULL DEFAULT 0,
                    company_name VARCHAR(30) NOT NULL DEFAULT '',
                    product_type VARCHAR(15) NOT NULL DEFAULT '',
                    owner_name VARCHAR(20),
                    serial VARCHAR(35),
                    description VARCHAR(60),
                    battery_life INTEGER NOT NULL DEFAULT 0,
                    owner_phone VARCHAR(14),
                    owner_ni VARCHAR(18),
                    product_state VARCHAR(10) NOT NULL DEFAULT 'New',
                    supplier_id INTEGER NOT NULL DEFAULT 0,
                    major VARCHAR(30) NOT NULL DEFAULT '',
                    img_file TEXT,
                    business_line_key VARCHAR(40) NOT NULL DEFAULT 'MOBILE',
                    template_key VARCHAR(80) NOT NULL DEFAULT 'mobile_device',
                    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
                )
                """.formatted(SCHEMA));

        s.execute("""
                CREATE TABLE %s.inventory_branch_stock_balance (
                    branch_id INTEGER NOT NULL,
                    product_id BIGINT NOT NULL,
                    quantity INTEGER NOT NULL DEFAULT 0,
                    reserved_qty INTEGER NOT NULL DEFAULT 0,
                    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    PRIMARY KEY (branch_id, product_id)
                )
                """.formatted(SCHEMA));

        s.execute("""
                CREATE TABLE %s.inventory_stock_ledger (
                    stock_ledger_id BIGSERIAL PRIMARY KEY,
                    branch_id INTEGER NOT NULL,
                    product_id BIGINT NOT NULL,
                    quantity_delta INTEGER NOT NULL,
                    movement_type VARCHAR(40) NOT NULL,
                    reference_type VARCHAR(40),
                    reference_id VARCHAR(64),
                    actor_name VARCHAR(100),
                    note VARCHAR(255),
                    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
                )
                """.formatted(SCHEMA));

        s.execute("""
                CREATE TABLE %s.inventory_product_unit (
                    product_unit_id BIGSERIAL PRIMARY KEY,
                    company_id INTEGER NOT NULL,
                    branch_id INTEGER NOT NULL,
                    product_id BIGINT NOT NULL,
                    tracking_type VARCHAR(20) NOT NULL,
                    unit_identifier VARCHAR(100) NOT NULL,
                    imei VARCHAR(32),
                    serial_number VARCHAR(100),
                    status VARCHAR(30) NOT NULL DEFAULT 'AVAILABLE',
                    condition_code VARCHAR(30) NOT NULL DEFAULT 'NEW',
                    supplier_id INTEGER,
                    purchase_reference_type VARCHAR(40),
                    purchase_reference_id VARCHAR(64),
                    purchase_line_id BIGINT,
                    sale_order_id BIGINT,
                    sale_order_detail_id BIGINT,
                    customer_id BIGINT,
                    current_transfer_id BIGINT,
                    acquisition_cost NUMERIC(19,4),
                    received_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    sold_at TIMESTAMP,
                    returned_at TIMESTAMP,
                    status_updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    version BIGINT NOT NULL DEFAULT 0
                )
                """.formatted(SCHEMA));
    }

    /** Mirrors V141 / V142. Only the columns the reports read. */
    private static void createOpenItemTables(Statement s) throws Exception {
        s.execute("""
                CREATE TABLE %s.ar_open_item (
                    open_item_id BIGSERIAL PRIMARY KEY,
                    company_id INTEGER NOT NULL,
                    branch_id INTEGER NOT NULL,
                    client_id INTEGER,
                    supplier_id INTEGER,
                    party_type VARCHAR(20) NOT NULL DEFAULT 'CLIENT',
                    source_type VARCHAR(30) NOT NULL,
                    source_id BIGINT,
                    document_ref VARCHAR(64),
                    document_date TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    due_date TIMESTAMP,
                    total_amount NUMERIC(19,4) NOT NULL DEFAULT 0,
                    settled_amount NUMERIC(19,4) NOT NULL DEFAULT 0,
                    remaining_amount NUMERIC(19,4) NOT NULL DEFAULT 0,
                    status VARCHAR(20) NOT NULL DEFAULT 'OPEN'
                )
                """.formatted(SCHEMA));

        s.execute("""
                CREATE TABLE %s.ap_open_item (
                    open_item_id BIGSERIAL PRIMARY KEY,
                    company_id INTEGER NOT NULL,
                    branch_id INTEGER NOT NULL,
                    supplier_id INTEGER NOT NULL,
                    source_type VARCHAR(30) NOT NULL,
                    source_id BIGINT,
                    document_ref VARCHAR(64),
                    document_date TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    due_date TIMESTAMP,
                    total_amount NUMERIC(19,4) NOT NULL DEFAULT 0,
                    settled_amount NUMERIC(19,4) NOT NULL DEFAULT 0,
                    remaining_amount NUMERIC(19,4) NOT NULL DEFAULT 0,
                    status VARCHAR(20) NOT NULL DEFAULT 'OPEN'
                )
                """.formatted(SCHEMA));
    }
}
