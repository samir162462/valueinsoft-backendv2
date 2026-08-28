-- =====================================================================
-- Reporting Phase 0.2 — the semantic layer.
--
-- THE PROBLEM THIS SOLVES
-- POS and purchasing data is sharded one table per branch inside each tenant
-- schema: "PosOrder_1", "PosOrder_2", "PosOrderDetail_1", "PosProduct_1",
-- "InventoryTransactions_1", supplier_1 ... The branch is encoded in the table
-- NAME, not in a column. Consequently every cross-branch question today has to
-- enumerate branches in Java and stitch the results together, which is why the
-- product has ~8 reports over a schema that could support 150.
--
-- THE FIX
-- Per tenant, generate `rpt_*` views that present one clean, company-wide,
-- branch-tagged relation per business entity. Report definitions then never see
-- sharding or legacy naming — they see `rpt_sales_order`.
--
-- WHY THE COLUMN LIST IS INTROSPECTED RATHER THAN HARD-CODED
-- `SELECT b, o.* FROM ...` freezes the column list at view-creation time and
-- cannot be widened by CREATE OR REPLACE VIEW. Worse, branch tables can drift
-- (see V194): a table created by an older build may lack `receipt_number` or
-- `idempotency_key`, and a naive UNION ALL would simply fail. So the generator
-- reads information_schema, takes the columns present in EVERY shard of a given
-- family, and emits an explicit, aligned column list. Missing columns are
-- reported by V194 rather than silently breaking the view.
--
-- The literal `branch_id` in each UNION ALL branch lets the planner prune
-- shards when a report filters on branch.
--
-- IDEMPOTENCY: views are dropped and recreated, so the function is safe to
-- re-run after any schema change and is called on tenant bootstrap and on
-- branch create/delete.
-- =====================================================================

-- ---------------------------------------------------------------------
-- Helper: does a table exist in a tenant schema?
-- ---------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.rpt_tenant_table_exists(target_schema TEXT, target_table TEXT)
RETURNS BOOLEAN AS $$
    SELECT EXISTS (
        SELECT 1 FROM information_schema.tables t
        WHERE t.table_schema = target_schema
          AND t.table_name  = target_table
    );
$$ LANGUAGE sql STABLE;

-- ---------------------------------------------------------------------
-- Helper: build a UNION ALL view over every "<base>_<branchId>" shard.
--
--   target_schema  c_42
--   base_name      PosOrder
--   view_name      rpt_sales_order
--   quoted_base    documentation only — shard names are read from the catalog
--                  and re-quoted by format(%I), so both "PosOrder_1" and
--                  supplier_1 are handled identically. Kept in the signature so
--                  call sites stay self-describing.
--
-- Emits: branch_id INT literal + the intersection of columns across shards.
-- If there are no shards, an empty-but-correctly-shaped view is skipped and a
-- notice is raised; V194 will report the tenant as drifted.
-- ---------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.rpt_build_branch_union_view(
    target_schema TEXT,
    base_name     TEXT,
    view_name     TEXT,
    quoted_base   BOOLEAN DEFAULT TRUE)
RETURNS VOID AS $$
DECLARE
    shard              RECORD;
    shard_count        INTEGER := 0;
    common_columns     TEXT[];
    column_list        TEXT;
    union_sql          TEXT := '';
    shard_branch_id    INTEGER;
    pattern            TEXT;
BEGIN
    pattern := '^' || base_name || '_[0-9]+$';

    -- Columns present on EVERY shard of this family.
    --
    -- branch_id and company_id are excluded on purpose: this function injects
    -- branch_id itself, and the enriched views layered on top inject
    -- company_id. If a shard already carried either name the SELECT list would
    -- contain a duplicate and CREATE VIEW would fail, so drop them here and let
    -- the generated value win.
    SELECT array_agg(c.column_name ORDER BY c.column_name)
      INTO common_columns
      FROM (
          SELECT col.column_name, COUNT(*) AS present_on
            FROM information_schema.tables t
            JOIN information_schema.columns col
              ON col.table_schema = t.table_schema
             AND col.table_name   = t.table_name
           WHERE t.table_schema = target_schema
             AND t.table_name ~ pattern
             AND col.column_name NOT IN ('branch_id', 'company_id')
           GROUP BY col.column_name
      ) c
     WHERE c.present_on = (
          SELECT COUNT(*) FROM information_schema.tables t2
           WHERE t2.table_schema = target_schema
             AND t2.table_name ~ pattern
     );

    SELECT COUNT(*) INTO shard_count
      FROM information_schema.tables t
     WHERE t.table_schema = target_schema
       AND t.table_name ~ pattern;

    IF shard_count = 0 OR common_columns IS NULL OR array_length(common_columns, 1) IS NULL THEN
        RAISE NOTICE 'rpt_build_branch_union_view: no shards for %.% — skipping %',
            target_schema, base_name, view_name;
        EXECUTE format('DROP VIEW IF EXISTS %I.%I', target_schema, view_name);
        RETURN;
    END IF;

    SELECT string_agg(format('%I', col), ', ' ORDER BY col)
      INTO column_list
      FROM unnest(common_columns) AS col;

    FOR shard IN
        SELECT t.table_name
          FROM information_schema.tables t
         WHERE t.table_schema = target_schema
           AND t.table_name ~ pattern
         ORDER BY (regexp_replace(t.table_name, '^.*_', ''))::BIGINT
    LOOP
        shard_branch_id := (regexp_replace(shard.table_name, '^.*_', ''))::INTEGER;

        IF union_sql <> '' THEN
            union_sql := union_sql || E'\n    UNION ALL\n    ';
        END IF;

        union_sql := union_sql || format(
            'SELECT %s::int AS branch_id, %s FROM %I.%I',
            shard_branch_id, column_list, target_schema, shard.table_name);
    END LOOP;

    EXECUTE format('DROP VIEW IF EXISTS %I.%I CASCADE', target_schema, view_name);
    EXECUTE format('CREATE VIEW %I.%I AS %s', target_schema, view_name, union_sql);
END;
$$ LANGUAGE plpgsql;

COMMENT ON FUNCTION public.rpt_build_branch_union_view(TEXT, TEXT, TEXT, BOOLEAN) IS
    'Generates a branch-tagged UNION ALL view over every <base>_<branchId> shard in a tenant schema, using the column intersection so shard drift cannot break the view.';

-- ---------------------------------------------------------------------
-- Helper: 1:1 view over a company-level table, adding company_id when the
-- table does not already carry it. No-op when the table is absent, so a tenant
-- that has not enabled a module simply does not get that view.
-- ---------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.rpt_passthrough_view(
    target_schema     TEXT,
    target_company_id INTEGER,
    source_table      TEXT,
    view_name         TEXT)
RETURNS VOID AS $$
DECLARE
    has_company_id BOOLEAN;
BEGIN
    IF NOT public.rpt_tenant_table_exists(target_schema, source_table) THEN
        EXECUTE format('DROP VIEW IF EXISTS %I.%I', target_schema, view_name);
        RETURN;
    END IF;

    SELECT EXISTS (
        SELECT 1 FROM information_schema.columns c
        WHERE c.table_schema = target_schema
          AND c.table_name   = source_table
          AND c.column_name  = 'company_id'
    ) INTO has_company_id;

    EXECUTE format('DROP VIEW IF EXISTS %I.%I CASCADE', target_schema, view_name);

    IF has_company_id THEN
        EXECUTE format('CREATE VIEW %I.%I AS SELECT s.* FROM %I.%I s',
                       target_schema, view_name, target_schema, source_table);
    ELSE
        EXECUTE format('CREATE VIEW %I.%I AS SELECT %s::int AS company_id, s.* FROM %I.%I s',
                       target_schema, view_name, target_company_id, target_schema, source_table);
    END IF;
END;
$$ LANGUAGE plpgsql;

COMMENT ON FUNCTION public.rpt_passthrough_view(TEXT, INTEGER, TEXT, TEXT) IS
    'Creates a 1:1 rpt_* view over a company-level tenant table, injecting company_id when absent. Silently skips tables the tenant does not have.';

-- ---------------------------------------------------------------------
-- Main entry point: build the whole rpt_* semantic layer for one tenant.
-- ---------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.ensure_reporting_views_for_tenant(
    target_schema     TEXT,
    target_company_id INTEGER)
RETURNS VOID AS $$
BEGIN
    IF target_schema IS NULL OR target_schema !~ '^c_[0-9]+$' THEN
        RAISE EXCEPTION 'Invalid tenant schema: %', target_schema;
    END IF;

    -- =================================================================
    -- 1. Branch-sharded families
    -- =================================================================
    PERFORM public.rpt_build_branch_union_view(target_schema, 'PosOrder',              'rpt_sales_order_base',        TRUE);
    PERFORM public.rpt_build_branch_union_view(target_schema, 'PosOrderDetail',        'rpt_sales_order_line',        TRUE);
    PERFORM public.rpt_build_branch_union_view(target_schema, 'PosProduct',            'rpt_pos_product',             TRUE);
    PERFORM public.rpt_build_branch_union_view(target_schema, 'InventoryTransactions', 'rpt_purchase_transaction',    TRUE);
    PERFORM public.rpt_build_branch_union_view(target_schema, 'supplier',              'rpt_supplier',                FALSE);

    -- =================================================================
    -- 2. Sales order, enriched.
    --
    -- Adds the canonical payment type, a date key for daily grouping, and
    -- net/discount arithmetic so no report has to repeat it. Legacy money
    -- columns are INTEGER; cast to NUMERIC(19,4) once, here, so downstream
    -- aggregates never integer-divide by accident.
    -- =================================================================
    DECLARE
        base_has RECORD;
        income_expr TEXT;
    BEGIN
        IF EXISTS (SELECT 1 FROM information_schema.views v
                    WHERE v.table_schema = target_schema
                      AND v.table_name  = 'rpt_sales_order_base') THEN

            -- "orderTime", "orderType", "orderTotal" and "orderDiscount" come
            -- from the original V0 baseline and exist on every shard ever
            -- created. "orderIncome" was added later, so a tenant provisioned
            -- by an older build may not have it on all shards, in which case
            -- the column intersection drops it from the base view. Probe
            -- instead of assuming; V194 reports the drift separately.
            SELECT EXISTS (
                SELECT 1 FROM information_schema.columns c
                WHERE c.table_schema = target_schema
                  AND c.table_name   = 'rpt_sales_order_base'
                  AND c.column_name  = 'orderIncome'
            ) AS has_income
            INTO base_has;

            income_expr := CASE WHEN base_has.has_income
                THEN 'COALESCE(o."orderIncome", 0)::numeric(19,4)'
                ELSE 'NULL::numeric(19,4)'
            END;

            EXECUTE format('DROP VIEW IF EXISTS %I.rpt_sales_order CASCADE', target_schema);
            EXECUTE format($fmt$
                CREATE VIEW %I.rpt_sales_order AS
                SELECT o.*,
                       %s::int                                            AS company_id,
                       (o."orderTime")::date                               AS order_date,
                       public.rpt_canonical_payment_type(o."orderType")    AS payment_type,
                       public.rpt_payment_type_is_cash_like(o."orderType") AS is_cash_like,
                       COALESCE(o."orderTotal",    0)::numeric(19,4)       AS gross_amount,
                       COALESCE(o."orderDiscount", 0)::numeric(19,4)       AS discount_amount,
                       (COALESCE(o."orderTotal", 0) - COALESCE(o."orderDiscount", 0))::numeric(19,4)
                                                                           AS net_amount,
                       %s                                                  AS income_amount
                  FROM %I.rpt_sales_order_base o
            $fmt$, target_schema, target_company_id, income_expr, target_schema);
        END IF;
    END;

    -- =================================================================
    -- 3. Company-level pass-through views.
    --
    -- These tables already carry branch_id, so the view exists only to give
    -- report definitions a single stable name and a company_id column. Built
    -- defensively: a tenant missing a module simply does not get that view,
    -- and V194 reports it.
    -- =================================================================

    -- Inventory
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'inventory_product',              'rpt_product');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'inventory_branch_product',       'rpt_branch_product');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'inventory_branch_stock_balance', 'rpt_stock_balance');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'inventory_stock_ledger',         'rpt_stock_ledger');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'inventory_stock_movement',       'rpt_stock_movement');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'inventory_product_unit',         'rpt_product_unit');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'inventory_document',             'rpt_document');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'inventory_document_line',        'rpt_document_line');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'inventory_product_price_history','rpt_price_history');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'inventory_fx_product_impact',    'rpt_fx_product_impact');

    -- Receivables / payables
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'ar_open_item',            'rpt_ar_open_item_base');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'ar_receipt_allocation',   'rpt_ar_allocation');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'ar_credit_note',          'rpt_ar_credit_note');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'ap_open_item',            'rpt_ap_open_item_base');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'ap_payment_allocation',   'rpt_ap_allocation');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'ap_debit_note',           'rpt_ap_debit_note');

    -- Parties, cash, HR, trade-in, loyalty, repair
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'Client',                  'rpt_client');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'ClientReceipts',          'rpt_client_receipt');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'PosShiftPeriod',          'rpt_shift');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'shift_cash_movement',     'rpt_shift_cash_movement');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'shift_event',             'rpt_shift_event');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'DamagedList',             'rpt_damaged_item');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'Expenses',                'rpt_expense');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'ExpensesStatic',          'rpt_expense_recurring');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'supplierReciepts',        'rpt_supplier_receipt');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'SupplierBProduct',        'rpt_supplier_bought_product');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'FixArea',                 'rpt_repair_order');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'fix_area_parts',          'rpt_repair_part');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'client_tradein_receipt',  'rpt_tradein_receipt');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'client_tradein_payment',  'rpt_tradein_payment');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'hr_employee',             'rpt_employee');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'hr_attendance_day',       'rpt_attendance_day');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'hr_attendance_log',       'rpt_attendance_log');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'hr_leave_request',        'rpt_leave_request');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'payroll_run',             'rpt_payroll_run');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'payroll_run_line',        'rpt_payroll_line');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'loyalty_ledger',          'rpt_loyalty_ledger');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'loyalty_account',         'rpt_loyalty_account');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'pos_device',              'rpt_pos_device');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'pos_sync_batch',          'rpt_pos_sync_batch');
    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'pos_offline_order_import','rpt_pos_offline_import');

    -- =================================================================
    -- 4. Aging enrichment on the AR/AP subledgers.
    --
    -- Bucketing is defined once here so aged receivable, aged payable, credit
    -- exposure and collection reports cannot disagree with each other.
    --
    -- The ::date casts are load-bearing, not noise: due_date is TIMESTAMP
    -- (V141/V142), and `date - timestamp` yields an INTERVAL in PostgreSQL,
    -- which neither casts to int nor compares against a day count. Removing
    -- them breaks the view.
    -- =================================================================
    IF EXISTS (SELECT 1 FROM information_schema.views v
                WHERE v.table_schema = target_schema AND v.table_name = 'rpt_ar_open_item_base') THEN
        EXECUTE format('DROP VIEW IF EXISTS %I.rpt_ar_open_item CASCADE', target_schema);
        EXECUTE format($fmt$
            CREATE VIEW %I.rpt_ar_open_item AS
            SELECT i.*,
                   GREATEST(0, CURRENT_DATE - i.due_date::date)::int AS days_overdue,
                   CASE
                       WHEN i.due_date IS NULL                    THEN 'unknown'
                       WHEN CURRENT_DATE <= i.due_date::date      THEN 'current'
                       WHEN CURRENT_DATE - i.due_date::date <= 30 THEN '1-30'
                       WHEN CURRENT_DATE - i.due_date::date <= 60 THEN '31-60'
                       WHEN CURRENT_DATE - i.due_date::date <= 90 THEN '61-90'
                       ELSE '90+'
                   END AS aging_bucket
              FROM %I.rpt_ar_open_item_base i
        $fmt$, target_schema, target_schema);
    END IF;

    IF EXISTS (SELECT 1 FROM information_schema.views v
                WHERE v.table_schema = target_schema AND v.table_name = 'rpt_ap_open_item_base') THEN
        EXECUTE format('DROP VIEW IF EXISTS %I.rpt_ap_open_item CASCADE', target_schema);
        EXECUTE format($fmt$
            CREATE VIEW %I.rpt_ap_open_item AS
            SELECT i.*,
                   GREATEST(0, CURRENT_DATE - i.due_date::date)::int AS days_overdue,
                   CASE
                       WHEN i.due_date IS NULL                    THEN 'unknown'
                       WHEN CURRENT_DATE <= i.due_date::date      THEN 'current'
                       WHEN CURRENT_DATE - i.due_date::date <= 30 THEN '1-30'
                       WHEN CURRENT_DATE - i.due_date::date <= 60 THEN '31-60'
                       WHEN CURRENT_DATE - i.due_date::date <= 90 THEN '61-90'
                       ELSE '90+'
                   END AS aging_bucket
              FROM %I.rpt_ap_open_item_base i
        $fmt$, target_schema, target_schema);
    END IF;

    -- =================================================================
    -- 5. General ledger, pre-filtered to this company.
    --
    -- finance_* lives in public keyed by company_id. Exposing it as a tenant
    -- view means a report definition can never forget the company predicate.
    -- =================================================================
    EXECUTE format('DROP VIEW IF EXISTS %I.rpt_gl_line CASCADE', target_schema);
    EXECUTE format($fmt$
        CREATE VIEW %I.rpt_gl_line AS
        SELECT l.journal_line_id,
               l.company_id,
               l.branch_id,
               l.journal_entry_id,
               l.line_number,
               l.posting_date                    AS gl_date,
               l.fiscal_period_id,
               e.journal_number,
               e.journal_type,
               e.status                          AS entry_status,
               e.is_closing_entry,
               e.posted_at,
               l.source_module,
               l.source_type,
               l.source_id,
               a.account_id,
               a.account_code,
               a.account_name,
               a.account_type,
               a.normal_balance,
               a.is_postable,
               l.debit_amount::numeric(19,4)     AS debit_amount,
               l.credit_amount::numeric(19,4)    AS credit_amount,
               (COALESCE(l.debit_amount,0) - COALESCE(l.credit_amount,0))::numeric(19,4)
                                                 AS signed_amount,
               -- Signed by the account's natural side, so summing a revenue or
               -- liability account yields a positive figure without every
               -- report re-deriving the sign rule.
               CASE WHEN a.normal_balance = 'credit'
                    THEN (COALESCE(l.credit_amount,0) - COALESCE(l.debit_amount,0))
                    ELSE (COALESCE(l.debit_amount,0) - COALESCE(l.credit_amount,0))
               END::numeric(19,4)                AS natural_amount,
               l.currency_code,
               l.exchange_rate,
               l.customer_id,
               l.supplier_id,
               l.product_id,
               l.cost_center_id,
               l.description
          FROM public.finance_journal_line l
          JOIN public.finance_journal_entry e
            ON e.company_id = l.company_id
           AND e.journal_entry_id = l.journal_entry_id
          JOIN public.finance_account a
            ON a.company_id = l.company_id
           AND a.account_id = l.account_id
         WHERE l.company_id = %s
    $fmt$, target_schema, target_company_id);
END;
$$ LANGUAGE plpgsql;

COMMENT ON FUNCTION public.ensure_reporting_views_for_tenant(TEXT, INTEGER) IS
    'Builds the full rpt_* semantic layer for one tenant. Idempotent; call on tenant bootstrap and whenever a branch is created or removed.';

-- ---------------------------------------------------------------------
-- Apply to every existing tenant.
-- ---------------------------------------------------------------------
DO $$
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

        PERFORM public.ensure_reporting_views_for_tenant(tenant_schema, company_record.id);
    END LOOP;
END;
$$;
