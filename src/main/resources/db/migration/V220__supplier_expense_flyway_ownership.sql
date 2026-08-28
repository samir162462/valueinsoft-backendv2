-- Retire supplier and expense schema repair from ordinary application requests.
-- A short lock timeout makes deployment fail safely instead of waiting indefinitely
-- behind a busy tenant table. Re-run Flyway during a quiet window if this occurs.
SET LOCAL lock_timeout = '3s';
SET LOCAL statement_timeout = '120s';

CREATE OR REPLACE FUNCTION public.ensure_supplier_lifecycle_for_branch(
    target_schema TEXT,
    target_company_id INTEGER,
    target_branch_id INTEGER
)
RETURNS VOID
LANGUAGE plpgsql
AS $$
DECLARE
    supplier_table TEXT := format('supplier_%s', target_branch_id);
    duplicate_names BOOLEAN;
    duplicate_phones BOOLEAN;
BEGIN
    IF target_company_id IS NULL OR target_company_id <= 0 THEN
        RAISE EXCEPTION 'target_company_id must be positive';
    END IF;
    IF target_branch_id IS NULL OR target_branch_id <= 0 THEN
        RAISE EXCEPTION 'target_branch_id must be positive';
    END IF;
    IF target_schema IS DISTINCT FROM format('c_%s', target_company_id) THEN
        RAISE EXCEPTION 'Tenant schema % does not match company %', target_schema, target_company_id;
    END IF;
    IF to_regnamespace(target_schema) IS NULL THEN
        RAISE EXCEPTION 'Tenant schema % does not exist', target_schema;
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM public."Branch"
        WHERE "branchId" = target_branch_id AND "companyId" = target_company_id
    ) THEN
        RAISE EXCEPTION 'Branch % does not belong to company %', target_branch_id, target_company_id;
    END IF;
    IF to_regclass(format('%I.%I', target_schema, supplier_table)) IS NULL THEN
        RAISE EXCEPTION 'Supplier table %.% does not exist', target_schema, supplier_table;
    END IF;

    EXECUTE format(
        'ALTER TABLE %I.%I
            ADD COLUMN IF NOT EXISTS "supplierStatus" VARCHAR(32) NOT NULL DEFAULT ''active'',
            ADD COLUMN IF NOT EXISTS "archivedAt" TIMESTAMP NULL,
            ADD COLUMN IF NOT EXISTS "archivedBy" INTEGER NULL,
            ADD COLUMN IF NOT EXISTS "archiveReason" VARCHAR(500) NULL,
            ADD COLUMN IF NOT EXISTS "normalizedSupplierName" VARCHAR(255),
            ADD COLUMN IF NOT EXISTS "normalizedSupplierPhone1" VARCHAR(64)',
        target_schema, supplier_table);

    EXECUTE format(
        'UPDATE %I.%I
         SET "normalizedSupplierName" = LOWER(REGEXP_REPLACE(TRIM(COALESCE("SupplierName", '''')), ''\s+'', '' '', ''g'')),
             "normalizedSupplierPhone1" = REGEXP_REPLACE(COALESCE("supplierPhone1", ''''), ''[^0-9+]'', '''', ''g'')
         WHERE "normalizedSupplierName" IS NULL OR "normalizedSupplierPhone1" IS NULL',
        target_schema, supplier_table);

    EXECUTE format(
        'SELECT EXISTS (
             SELECT 1 FROM %I.%I
             WHERE COALESCE("normalizedSupplierName", '''') <> ''''
             GROUP BY "normalizedSupplierName" HAVING COUNT(*) > 1
         )',
        target_schema, supplier_table) INTO duplicate_names;

    IF duplicate_names THEN
        EXECUTE format(
            'CREATE INDEX IF NOT EXISTS %I ON %I.%I ("normalizedSupplierName")',
            format('idx_supplier_%s_%s_normalized_name_lookup', target_company_id, target_branch_id),
            target_schema, supplier_table);
    ELSE
        EXECUTE format(
            'CREATE UNIQUE INDEX IF NOT EXISTS %I ON %I.%I ("normalizedSupplierName") WHERE "normalizedSupplierName" <> ''''',
            format('ux_supplier_%s_%s_normalized_name', target_company_id, target_branch_id),
            target_schema, supplier_table);
    END IF;

    EXECUTE format(
        'SELECT EXISTS (
             SELECT 1 FROM %I.%I
             WHERE COALESCE("normalizedSupplierPhone1", '''') <> ''''
             GROUP BY "normalizedSupplierPhone1" HAVING COUNT(*) > 1
         )',
        target_schema, supplier_table) INTO duplicate_phones;

    IF duplicate_phones THEN
        EXECUTE format(
            'CREATE INDEX IF NOT EXISTS %I ON %I.%I ("normalizedSupplierPhone1")',
            format('idx_supplier_%s_%s_normalized_phone1_lookup', target_company_id, target_branch_id),
            target_schema, supplier_table);
    ELSE
        EXECUTE format(
            'CREATE UNIQUE INDEX IF NOT EXISTS %I ON %I.%I ("normalizedSupplierPhone1") WHERE "normalizedSupplierPhone1" <> ''''',
            format('ux_supplier_%s_%s_normalized_phone1', target_company_id, target_branch_id),
            target_schema, supplier_table);
    END IF;
END;
$$;

COMMENT ON FUNCTION public.ensure_supplier_lifecycle_for_branch(TEXT, INTEGER, INTEGER) IS
    'Flyway-owned supplier lifecycle foundation for migration and one-time branch provisioning; never call from ordinary requests.';

CREATE OR REPLACE FUNCTION public.ensure_expense_foundation_for_tenant(
    target_schema TEXT,
    target_company_id INTEGER
)
RETURNS VOID
LANGUAGE plpgsql
AS $$
BEGIN
    IF target_company_id IS NULL OR target_company_id <= 0 THEN
        RAISE EXCEPTION 'target_company_id must be positive';
    END IF;
    IF target_schema IS DISTINCT FROM format('c_%s', target_company_id) THEN
        RAISE EXCEPTION 'Tenant schema % does not match company %', target_schema, target_company_id;
    END IF;
    IF to_regnamespace(target_schema) IS NULL THEN
        RAISE EXCEPTION 'Tenant schema % does not exist', target_schema;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM public."Company" WHERE id = target_company_id) THEN
        RAISE EXCEPTION 'Company % does not exist', target_company_id;
    END IF;

    EXECUTE format(
        'CREATE TABLE IF NOT EXISTS %I."Expenses" (
            "eId" INTEGER GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
            type VARCHAR(20), amount MONEY, "time" TIMESTAMP WITHOUT TIME ZONE,
            "branchId" INTEGER, "user" VARCHAR(25), name VARCHAR(50), period VARCHAR(20)
        )', target_schema);
    EXECUTE format(
        'CREATE TABLE IF NOT EXISTS %I."ExpensesStatic" (
            "eId" INTEGER GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
            type VARCHAR(20), amount MONEY, "time" TIMESTAMP WITHOUT TIME ZONE,
            "branchId" INTEGER, "user" VARCHAR(25), name VARCHAR(50), period VARCHAR(20)
        )', target_schema);

    EXECUTE format(
        'ALTER TABLE %I."Expenses"
            ADD COLUMN IF NOT EXISTS period VARCHAR(20),
            ADD COLUMN IF NOT EXISTS expense_account_id UUID,
            ADD COLUMN IF NOT EXISTS payment_account_id UUID,
            ADD COLUMN IF NOT EXISTS posted_journal_entry_id UUID',
        target_schema);
    EXECUTE format(
        'ALTER TABLE %I."ExpensesStatic"
            ADD COLUMN IF NOT EXISTS period VARCHAR(20),
            ADD COLUMN IF NOT EXISTS expense_account_id UUID,
            ADD COLUMN IF NOT EXISTS payment_account_id UUID,
            ADD COLUMN IF NOT EXISTS posted_journal_entry_id UUID,
            ADD COLUMN IF NOT EXISTS last_posted_date DATE,
            ADD COLUMN IF NOT EXISTS next_due_date DATE,
            ADD COLUMN IF NOT EXISTS auto_post_enabled BOOLEAN DEFAULT FALSE',
        target_schema);

    EXECUTE format(
        'CREATE TABLE IF NOT EXISTS %I."ExpensesStaticHistory" (
            id INTEGER GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
            static_expense_id INTEGER NOT NULL,
            due_date DATE NOT NULL,
            posting_date DATE NOT NULL,
            amount MONEY,
            status VARCHAR(20) DEFAULT ''posted'',
            expense_id INTEGER,
            journal_entry_id UUID,
            created_at TIMESTAMP WITHOUT TIME ZONE DEFAULT CURRENT_TIMESTAMP,
            created_by INTEGER,
            CONSTRAINT "ExpensesStaticHistory_static_fkey"
                FOREIGN KEY (static_expense_id)
                REFERENCES %I."ExpensesStatic" ("eId") ON DELETE CASCADE
        )',
        target_schema, target_schema);

    EXECUTE format(
        'CREATE INDEX IF NOT EXISTS %I ON %I."Expenses" ("branchId", "time" DESC)',
        format('idx_expenses_%s_branch_time', target_company_id), target_schema);
    EXECUTE format(
        'CREATE INDEX IF NOT EXISTS %I ON %I."ExpensesStatic" ("branchId", name)',
        format('idx_expenses_static_%s_branch_name', target_company_id), target_schema);
    EXECUTE format(
        'CREATE INDEX IF NOT EXISTS %I ON %I."ExpensesStaticHistory" (static_expense_id, due_date DESC)',
        format('idx_expenses_static_history_%s_due', target_company_id), target_schema);
END;
$$;

COMMENT ON FUNCTION public.ensure_expense_foundation_for_tenant(TEXT, INTEGER) IS
    'Flyway-owned expense foundation for migration and one-time company provisioning; never call from ordinary requests.';

-- Keep application provisioning on its existing Flyway-owned entry points.
-- The renamed implementations preserve the V214/V215 behavior; these wrappers
-- append the V220 foundations without adding schema SQL to Java.
ALTER FUNCTION public.provision_branch_legacy_tables(INTEGER, INTEGER)
    RENAME TO provision_branch_legacy_tables_v214;

CREATE OR REPLACE FUNCTION public.provision_branch_legacy_tables(
    target_company_id INTEGER,
    target_branch_id INTEGER
)
RETURNS VOID
LANGUAGE plpgsql
AS $$
BEGIN
    PERFORM public.provision_branch_legacy_tables_v214(target_company_id, target_branch_id);
    PERFORM public.ensure_supplier_lifecycle_for_branch(
        format('c_%s', target_company_id),
        target_company_id,
        target_branch_id
    );
END;
$$;

ALTER FUNCTION public.complete_new_company_tenant_provisioning(TEXT, INTEGER)
    RENAME TO complete_new_company_tenant_provisioning_v215;

CREATE OR REPLACE FUNCTION public.complete_new_company_tenant_provisioning(
    target_schema TEXT,
    target_company_id INTEGER
)
RETURNS BOOLEAN
LANGUAGE plpgsql
AS $$
BEGIN
    PERFORM public.ensure_expense_foundation_for_tenant(target_schema, target_company_id);
    RETURN public.complete_new_company_tenant_provisioning_v215(target_schema, target_company_id);
END;
$$;

DO $$
DECLARE
    branch_record RECORD;
BEGIN
    FOR branch_record IN
        SELECT "companyId" AS company_id, "branchId" AS branch_id
        FROM public."Branch"
        WHERE "companyId" IS NOT NULL AND "branchId" IS NOT NULL
        ORDER BY "companyId", "branchId"
    LOOP
        IF to_regnamespace(format('c_%s', branch_record.company_id)) IS NOT NULL
           AND to_regclass(format('%I.%I',
                   format('c_%s', branch_record.company_id),
                   format('supplier_%s', branch_record.branch_id))) IS NOT NULL THEN
            PERFORM public.ensure_supplier_lifecycle_for_branch(
                format('c_%s', branch_record.company_id),
                branch_record.company_id,
                branch_record.branch_id);
        END IF;
    END LOOP;
END;
$$;

DO $$
DECLARE
    company_record RECORD;
BEGIN
    FOR company_record IN
        SELECT id AS company_id FROM public."Company" WHERE id IS NOT NULL ORDER BY id
    LOOP
        IF to_regnamespace(format('c_%s', company_record.company_id)) IS NOT NULL THEN
            PERFORM public.ensure_expense_foundation_for_tenant(
                format('c_%s', company_record.company_id),
                company_record.company_id);
        END IF;
    END LOOP;
END;
$$;
