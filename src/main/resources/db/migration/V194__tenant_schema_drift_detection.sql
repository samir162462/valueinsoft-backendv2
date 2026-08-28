-- =====================================================================
-- Reporting Phase 0.0b — make tenant schema drift visible.
--
-- WHY THIS EXISTS
-- A large amount of tenant DDL still lives in Java strings inside
-- `DbCompany` (company-level tables) and `DbBranch` (the branch-sharded
-- "PosOrder_<b>" / "PosOrderDetail_<b>" / "PosProduct_<b>" /
-- "InventoryTransactions_<b>" / supplier_<b> family). Those statements run at
-- provisioning time, so a tenant created by an older build can be missing
-- tables, columns or indexes that a newer tenant has.
--
-- The reporting semantic layer (V196) unions branch tables together and the
-- fact tables (V197) aggregate them, so silent drift becomes silently wrong
-- numbers. Rather than rewrite ~700 lines of Java DDL in one risky migration
-- (that is Phase 0.0c), this migration makes drift *detectable*: a registry of
-- what every tenant is expected to have, and two functions that report what is
-- actually missing.
--
-- Consumers:
--   * the `ops.data_integrity` report (Phase 2)
--   * CI: a test asserts rpt_tenant_schema_drift_all() returns zero rows
--   * V196 skips generating a view whose base tables are absent, and records why
-- =====================================================================

-- ---------------------------------------------------------------------
-- Registry of expected tenant objects.
-- scope = 'company'  -> exactly one object per tenant schema
-- scope = 'branch'   -> one object per row in the tenant's "Branch" table,
--                       named '<object_name>_<branchId>'
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.rpt_tenant_expected_object (
    object_name    TEXT    NOT NULL,
    scope          TEXT    NOT NULL,
    object_kind    TEXT    NOT NULL DEFAULT 'table',
    owner_module   TEXT    NOT NULL,
    created_by_src TEXT    NOT NULL,
    is_required    BOOLEAN NOT NULL DEFAULT TRUE,
    notes          TEXT,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT rpt_tenant_expected_object_pk PRIMARY KEY (object_name, scope),
    CONSTRAINT rpt_tenant_expected_object_scope_ck CHECK (scope IN ('company', 'branch')),
    CONSTRAINT rpt_tenant_expected_object_kind_ck  CHECK (object_kind IN ('table', 'view', 'sequence')),
    CONSTRAINT rpt_tenant_expected_object_src_ck   CHECK (created_by_src IN ('flyway', 'DbCompany', 'DbBranch'))
);

COMMENT ON TABLE public.rpt_tenant_expected_object IS
    'What every tenant schema must contain. created_by_src flags objects still provisioned by Java DDL rather than Flyway (Phase 0.0c backlog).';

INSERT INTO public.rpt_tenant_expected_object
    (object_name, scope, object_kind, owner_module, created_by_src, notes)
VALUES
    -- ---- branch-sharded legacy tables (DbBranch) --------------------
    ('PosOrder',              'branch',  'table', 'pos',       'DbBranch',  'Sales header. Branch implied by table name; no branchId column.'),
    ('PosOrderDetail',        'branch',  'table', 'pos',       'DbBranch',  'Sales line. FK to PosOrder of the same branch.'),
    ('PosProduct',            'branch',  'table', 'pos',       'DbBranch',  'Legacy per-branch catalog.'),
    ('InventoryTransactions', 'branch',  'table', 'inventory', 'DbBranch',  'Purchases / stock transactions.'),
    ('supplier',              'branch',  'table', 'suppliers', 'DbBranch',  'Per-branch supplier master (unquoted, lowercase).'),

    -- ---- company-level legacy tables (DbCompany) --------------------
    ('users',                 'company', 'table', 'users',     'DbCompany', NULL),
    ('Branch',                'company', 'table', 'core',      'DbCompany', NULL),
    ('Client',                'company', 'table', 'clients',   'DbCompany', NULL),
    ('ClientReceipts',        'company', 'table', 'clients',   'DbCompany', NULL),
    ('MainMajor',             'company', 'table', 'inventory', 'DbCompany', NULL),
    ('PosCateJson',           'company', 'table', 'pos',       'DbCompany', NULL),
    ('PosShiftPeriod',        'company', 'table', 'pos',       'DbCompany', NULL),
    ('DamagedList',           'company', 'table', 'inventory', 'DbCompany', NULL),
    ('SupplierBProduct',      'company', 'table', 'suppliers', 'DbCompany', NULL),
    ('supplierReciepts',      'company', 'table', 'suppliers', 'DbCompany', 'Legacy misspelling is intentional.'),
    ('CompanyAnalysis',       'company', 'table', 'dashboard', 'DbCompany', NULL),
    ('FixArea',               'company', 'table', 'repair',    'DbCompany', NULL),
    ('Expenses',              'company', 'table', 'finance',   'DbCompany', NULL),
    ('ExpensesStatic',        'company', 'table', 'finance',   'DbCompany', NULL),
    ('pos_receipt_sequences', 'company', 'table', 'pos',       'DbCompany', NULL),
    ('shift_event',           'company', 'table', 'pos',       'DbCompany', NULL),
    ('shift_cash_movement',   'company', 'table', 'pos',       'DbCompany', NULL),

    -- ---- company-level modern tables (Flyway) -----------------------
    ('inventory_product',                'company', 'table', 'inventory', 'flyway', NULL),
    ('inventory_branch_product',         'company', 'table', 'inventory', 'flyway', NULL),
    ('inventory_branch_stock_balance',   'company', 'table', 'inventory', 'flyway', NULL),
    ('inventory_stock_ledger',           'company', 'table', 'inventory', 'flyway', NULL),
    ('inventory_stock_movement',         'company', 'table', 'inventory', 'flyway', NULL),
    ('inventory_product_unit',           'company', 'table', 'inventory', 'flyway', NULL),
    ('inventory_document',               'company', 'table', 'inventory', 'flyway', NULL),
    ('inventory_document_line',          'company', 'table', 'inventory', 'flyway', NULL),
    ('ar_open_item',                     'company', 'table', 'finance',   'flyway', NULL),
    ('ar_receipt_allocation',            'company', 'table', 'finance',   'flyway', NULL),
    ('ap_open_item',                     'company', 'table', 'finance',   'flyway', NULL),
    ('ap_payment_allocation',            'company', 'table', 'finance',   'flyway', NULL),
    ('client_tradein_receipt',           'company', 'table', 'clients',   'flyway', NULL),
    ('hr_employee',                      'company', 'table', 'hr',        'flyway', NULL),
    ('hr_attendance_day',                'company', 'table', 'hr',        'flyway', NULL),
    ('payroll_run',                      'company', 'table', 'hr',        'flyway', NULL),
    ('payroll_run_line',                 'company', 'table', 'hr',        'flyway', NULL),
    ('loyalty_program_config',           'company', 'table', 'clients',   'flyway', 'Brought under Flyway by V193.'),
    ('loyalty_account',                  'company', 'table', 'clients',   'flyway', 'Brought under Flyway by V193.'),
    ('loyalty_ledger',                   'company', 'table', 'clients',   'flyway', 'Brought under Flyway by V193.'),
    ('loyalty_reward',                   'company', 'table', 'clients',   'flyway', 'Brought under Flyway by V193.'),
    ('loyalty_redemption',               'company', 'table', 'clients',   'flyway', 'Brought under Flyway by V193.')
ON CONFLICT (object_name, scope) DO UPDATE
SET object_kind    = EXCLUDED.object_kind,
    owner_module   = EXCLUDED.owner_module,
    created_by_src = EXCLUDED.created_by_src,
    is_required    = EXCLUDED.is_required,
    notes          = EXCLUDED.notes;

-- ---------------------------------------------------------------------
-- Drift report for one tenant.
-- ---------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.rpt_tenant_schema_drift(target_schema TEXT)
RETURNS TABLE (
    schema_name    TEXT,
    company_id     INTEGER,
    object_name    TEXT,
    scope          TEXT,
    branch_id      INTEGER,
    owner_module   TEXT,
    created_by_src TEXT,
    issue          TEXT
) AS $$
DECLARE
    resolved_company_id INTEGER;
    branch_table_exists BOOLEAN;
BEGIN
    IF target_schema IS NULL OR target_schema !~ '^c_[0-9]+$' THEN
        RAISE EXCEPTION 'Invalid tenant schema: %', target_schema;
    END IF;

    resolved_company_id := substring(target_schema FROM 3)::INTEGER;

    SELECT EXISTS (
        SELECT 1 FROM information_schema.tables t
        WHERE t.table_schema = target_schema AND t.table_name = 'Branch'
    ) INTO branch_table_exists;

    -- Company-scoped expectations: one object per tenant.
    RETURN QUERY
    SELECT target_schema,
           resolved_company_id,
           e.object_name,
           e.scope,
           NULL::INTEGER,
           e.owner_module,
           e.created_by_src,
           'MISSING_OBJECT'::TEXT
    FROM public.rpt_tenant_expected_object e
    WHERE e.scope = 'company'
      AND e.is_required
      AND NOT EXISTS (
          SELECT 1 FROM information_schema.tables t
          WHERE t.table_schema = target_schema
            AND t.table_name = e.object_name
      );

    -- Branch-scoped expectations: one object per branch row.
    IF branch_table_exists THEN
        RETURN QUERY EXECUTE format($fmt$
            SELECT %L::TEXT,
                   %s::INTEGER,
                   e.object_name,
                   e.scope,
                   b."branchId"::INTEGER,
                   e.owner_module,
                   e.created_by_src,
                   'MISSING_BRANCH_OBJECT'::TEXT
            FROM public.rpt_tenant_expected_object e
            CROSS JOIN %I."Branch" b
            WHERE e.scope = 'branch'
              AND e.is_required
              AND NOT EXISTS (
                  SELECT 1 FROM information_schema.tables t
                  WHERE t.table_schema = %L
                    AND t.table_name = e.object_name || '_' || b."branchId"
              )
        $fmt$, target_schema, resolved_company_id, target_schema, target_schema);
    ELSE
        RETURN QUERY
        SELECT target_schema,
               resolved_company_id,
               'Branch'::TEXT,
               'company'::TEXT,
               NULL::INTEGER,
               'core'::TEXT,
               'DbCompany'::TEXT,
               'BRANCH_TABLE_ABSENT_CANNOT_CHECK_BRANCH_SCOPE'::TEXT;
    END IF;

    -- Column-level drift on the branch-sharded sales tables: every
    -- "PosOrder_<b>" in a tenant must expose an identical column set, otherwise
    -- the UNION ALL view in V196 silently narrows to the intersection.
    IF branch_table_exists THEN
        RETURN QUERY EXECUTE format($fmt$
            WITH branch_tables AS (
                SELECT t.table_name,
                       split_part(t.table_name, '_', 1) AS base_name
                FROM information_schema.tables t
                WHERE t.table_schema = %L
                  AND t.table_name ~ '^(PosOrder|PosOrderDetail|PosProduct|InventoryTransactions|supplier)_[0-9]+$'
            ),
            cols AS (
                SELECT bt.base_name, bt.table_name, c.column_name
                FROM branch_tables bt
                JOIN information_schema.columns c
                  ON c.table_schema = %L AND c.table_name = bt.table_name
            ),
            per_base AS (
                SELECT base_name,
                       column_name,
                       COUNT(*) AS tables_with_column,
                       (SELECT COUNT(*) FROM branch_tables b2 WHERE b2.base_name = cols.base_name) AS tables_total
                FROM cols
                GROUP BY base_name, column_name
            )
            SELECT %L::TEXT,
                   %s::INTEGER,
                   per_base.base_name || '.' || per_base.column_name,
                   'branch'::TEXT,
                   NULL::INTEGER,
                   'schema'::TEXT,
                   'DbBranch'::TEXT,
                   'COLUMN_PRESENT_ON_ONLY_SOME_BRANCH_TABLES'::TEXT
            FROM per_base
            WHERE per_base.tables_with_column < per_base.tables_total
        $fmt$, target_schema, target_schema, target_schema, resolved_company_id);
    END IF;
END;
$$ LANGUAGE plpgsql STABLE;

COMMENT ON FUNCTION public.rpt_tenant_schema_drift(TEXT) IS
    'Returns every expected-but-missing object for one tenant schema, plus column drift across branch-sharded tables. Zero rows means the schema is healthy.';

-- ---------------------------------------------------------------------
-- Drift report across every tenant.
-- ---------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.rpt_tenant_schema_drift_all()
RETURNS TABLE (
    schema_name    TEXT,
    company_id     INTEGER,
    object_name    TEXT,
    scope          TEXT,
    branch_id      INTEGER,
    owner_module   TEXT,
    created_by_src TEXT,
    issue          TEXT
) AS $$
DECLARE
    company_record RECORD;
    tenant_schema  TEXT;
BEGIN
    FOR company_record IN SELECT id FROM public."Company" ORDER BY id LOOP
        tenant_schema := format('c_%s', company_record.id);

        IF NOT EXISTS (
            SELECT 1 FROM information_schema.schemata s
            WHERE s.schema_name = tenant_schema
        ) THEN
            CONTINUE;
        END IF;

        RETURN QUERY SELECT * FROM public.rpt_tenant_schema_drift(tenant_schema);
    END LOOP;
END;
$$ LANGUAGE plpgsql STABLE;

COMMENT ON FUNCTION public.rpt_tenant_schema_drift_all() IS
    'Fleet-wide tenant schema drift. Backs the ops.data_integrity report and the CI drift gate.';
