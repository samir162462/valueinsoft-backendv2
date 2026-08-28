-- =====================================================================
-- Reporting Phase 0.3 — daily fact tables.
--
-- WHY THIS EXISTS
-- The rpt_* views from V196 are correct but they scan raw, branch-sharded
-- tables. That is fine for a document register over one week; it is not fine
-- for "margin by product by month across 12 branches for two years", which is
-- what the analytical half of the catalog asks for.
--
-- These pre-aggregate the three high-volume grains once, incrementally, so
-- reports read a few thousand rows instead of a few million. A report
-- definition declares data_source_mode = 'fact' to read them, or 'live' to read
-- the view; the API response carries dataFreshness either way, so a user always
-- knows whether they are looking at an exact or an as-of number.
--
-- REFRESH CONTRACT
--   * ReportFactRefreshJob rebuilds the current day every 15 minutes and the
--     trailing 7 days nightly. The 7-day window exists because offline POS
--     devices (V74-V88) can import orders days after the sale.
--   * Refresh is delete-then-insert per (company, branch, date) partition key,
--     which makes it idempotent and safe to re-run for any window.
--   * public.rpt_fact_watermark records the last successful run so the job can
--     resume, and so ops can see a stalled tenant.
--
-- Facts live in the tenant schema next to the data they summarize, so a tenant
-- drop takes its facts with it.
-- =====================================================================

-- ---------------------------------------------------------------------
-- Fleet-wide refresh bookkeeping (shared).
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.rpt_fact_watermark (
    company_id        INTEGER     NOT NULL,
    fact_name         TEXT        NOT NULL,
    last_refreshed_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    refreshed_from    DATE        NOT NULL,
    refreshed_to      DATE        NOT NULL,
    rows_written      BIGINT      NOT NULL DEFAULT 0,
    duration_ms       INTEGER     NOT NULL DEFAULT 0,
    last_status       TEXT        NOT NULL DEFAULT 'ok',
    last_error        TEXT,
    CONSTRAINT rpt_fact_watermark_pk PRIMARY KEY (company_id, fact_name),
    CONSTRAINT rpt_fact_watermark_status_ck CHECK (last_status IN ('ok', 'failed', 'skipped')),
    CONSTRAINT rpt_fact_watermark_window_ck  CHECK (refreshed_from <= refreshed_to)
);

COMMENT ON TABLE public.rpt_fact_watermark IS
    'Last successful refresh per tenant and fact. Drives ReportFactRefreshJob resume logic and the dataFreshness field on report responses.';

CREATE INDEX IF NOT EXISTS idx_rpt_fact_watermark_stale
    ON public.rpt_fact_watermark (last_refreshed_at)
    WHERE last_status <> 'ok';

-- ---------------------------------------------------------------------
-- Per-tenant fact tables.
-- ---------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.ensure_reporting_facts_for_tenant(
    target_schema     TEXT,
    target_company_id INTEGER)
RETURNS VOID AS $$
BEGIN
    IF target_schema IS NULL OR target_schema !~ '^c_[0-9]+$' THEN
        RAISE EXCEPTION 'Invalid tenant schema: %', target_schema;
    END IF;

    -- =================================================================
    -- Sales line fact.
    -- Grain: date x branch x product x payment_type x cashier.
    -- =================================================================
    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.rpt_fact_sales_line_daily (
            company_id       INTEGER       NOT NULL,
            branch_id        INTEGER       NOT NULL,
            sale_date        DATE          NOT NULL,
            product_id       INTEGER,
            product_name     TEXT,
            payment_type     TEXT          NOT NULL,
            cashier          TEXT,
            order_count      INTEGER       NOT NULL DEFAULT 0,
            line_count       INTEGER       NOT NULL DEFAULT 0,
            quantity         NUMERIC(19,4) NOT NULL DEFAULT 0,
            gross_amount     NUMERIC(19,4) NOT NULL DEFAULT 0,
            discount_amount  NUMERIC(19,4) NOT NULL DEFAULT 0,
            net_amount       NUMERIC(19,4) NOT NULL DEFAULT 0,
            cost_amount      NUMERIC(19,4) NOT NULL DEFAULT 0,
            margin_amount    NUMERIC(19,4) NOT NULL DEFAULT 0,
            bounced_quantity NUMERIC(19,4) NOT NULL DEFAULT 0,
            refreshed_at     TIMESTAMPTZ   NOT NULL DEFAULT NOW()
        )', target_schema);

    -- No declared PRIMARY KEY: product_id and cashier are legitimately NULL for
    -- legacy rows, and a PK would force them NOT NULL. Grain uniqueness is
    -- enforced by an expression index over their COALESCEd form instead.
    EXECUTE format(
        'CREATE UNIQUE INDEX IF NOT EXISTS idx_rpt_fact_sales_line_daily_grain
           ON %I.rpt_fact_sales_line_daily
              (branch_id, sale_date, COALESCE(product_id, -1), payment_type, COALESCE(cashier, ''''))',
        target_schema);
    EXECUTE format(
        'CREATE INDEX IF NOT EXISTS idx_rpt_fact_sales_line_daily_date
           ON %I.rpt_fact_sales_line_daily (sale_date DESC, branch_id)', target_schema);
    EXECUTE format(
        'CREATE INDEX IF NOT EXISTS idx_rpt_fact_sales_line_daily_product
           ON %I.rpt_fact_sales_line_daily (product_id, sale_date DESC)', target_schema);

    -- =================================================================
    -- Stock movement fact.
    -- Grain: date x branch x product x move_type.
    -- =================================================================
    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.rpt_fact_stock_move_daily (
            company_id    INTEGER       NOT NULL,
            branch_id     INTEGER       NOT NULL,
            move_date     DATE          NOT NULL,
            product_id    BIGINT,
            move_type     TEXT          NOT NULL,
            qty_in        NUMERIC(19,4) NOT NULL DEFAULT 0,
            qty_out       NUMERIC(19,4) NOT NULL DEFAULT 0,
            value_in      NUMERIC(19,4) NOT NULL DEFAULT 0,
            value_out     NUMERIC(19,4) NOT NULL DEFAULT 0,
            move_count    INTEGER       NOT NULL DEFAULT 0,
            refreshed_at  TIMESTAMPTZ   NOT NULL DEFAULT NOW()
        )', target_schema);

    EXECUTE format(
        'CREATE UNIQUE INDEX IF NOT EXISTS idx_rpt_fact_stock_move_daily_grain
           ON %I.rpt_fact_stock_move_daily
              (branch_id, move_date, COALESCE(product_id, -1), move_type)', target_schema);
    EXECUTE format(
        'CREATE INDEX IF NOT EXISTS idx_rpt_fact_stock_move_daily_date
           ON %I.rpt_fact_stock_move_daily (move_date DESC, branch_id)', target_schema);

    -- =================================================================
    -- General ledger fact.
    -- Grain: date x branch x account.
    -- =================================================================
    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.rpt_fact_gl_daily (
            company_id     INTEGER       NOT NULL,
            branch_id      INTEGER,
            gl_date        DATE          NOT NULL,
            account_id     UUID          NOT NULL,
            account_code   VARCHAR(64)   NOT NULL,
            account_type   VARCHAR(32)   NOT NULL,
            debit_amount   NUMERIC(19,4) NOT NULL DEFAULT 0,
            credit_amount  NUMERIC(19,4) NOT NULL DEFAULT 0,
            natural_amount NUMERIC(19,4) NOT NULL DEFAULT 0,
            line_count     INTEGER       NOT NULL DEFAULT 0,
            refreshed_at   TIMESTAMPTZ   NOT NULL DEFAULT NOW()
        )', target_schema);

    EXECUTE format(
        'CREATE UNIQUE INDEX IF NOT EXISTS idx_rpt_fact_gl_daily_grain
           ON %I.rpt_fact_gl_daily (gl_date, COALESCE(branch_id, -1), account_id)', target_schema);
    EXECUTE format(
        'CREATE INDEX IF NOT EXISTS idx_rpt_fact_gl_daily_account
           ON %I.rpt_fact_gl_daily (account_id, gl_date DESC)', target_schema);
    EXECUTE format(
        'CREATE INDEX IF NOT EXISTS idx_rpt_fact_gl_daily_type
           ON %I.rpt_fact_gl_daily (account_type, gl_date DESC)', target_schema);
END;
$$ LANGUAGE plpgsql;

COMMENT ON FUNCTION public.ensure_reporting_facts_for_tenant(TEXT, INTEGER) IS
    'Idempotently creates the daily reporting fact tables and their indexes in a tenant schema.';

-- =====================================================================
-- Refresh: sales line fact for a date window.
--
-- Deliberately delete-then-insert over the whole window so a re-run always
-- converges, including when an offline batch back-fills an old day or an order
-- is voided. Returns rows written.
-- =====================================================================
CREATE OR REPLACE FUNCTION public.rpt_refresh_fact_sales_line_daily(
    target_schema     TEXT,
    target_company_id INTEGER,
    window_from       DATE,
    window_to         DATE)
RETURNS BIGINT AS $$
DECLARE
    written    BIGINT := 0;
    cost_join  TEXT;
    cost_expr  TEXT;
BEGIN
    IF target_schema IS NULL OR target_schema !~ '^c_[0-9]+$' THEN
        RAISE EXCEPTION 'Invalid tenant schema: %', target_schema;
    END IF;
    IF window_from > window_to THEN
        RAISE EXCEPTION 'Invalid refresh window: % .. %', window_from, window_to;
    END IF;

    -- The semantic layer must exist; a tenant with no branches has no view.
    IF NOT EXISTS (SELECT 1 FROM information_schema.views v
                    WHERE v.table_schema = target_schema
                      AND v.table_name  = 'rpt_sales_order') THEN
        RETURN 0;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.views v
                    WHERE v.table_schema = target_schema
                      AND v.table_name  = 'rpt_sales_order_line') THEN
        RETURN 0;
    END IF;

    EXECUTE format(
        'DELETE FROM %I.rpt_fact_sales_line_daily WHERE sale_date BETWEEN $1 AND $2',
        target_schema) USING window_from, window_to;

    -- Cost basis: the legacy sales line carries no cost column, so fall back to
    -- the product's buying price ("bPrice") on the branch catalog. A tenant
    -- with no PosProduct shards has no rpt_pos_product view, in which case cost
    -- and margin are reported as zero rather than failing the refresh — the
    -- report definition marks margin as approximate either way. Phase 1
    -- replaces this with moving-average cost from the modern catalog.
    IF EXISTS (SELECT 1 FROM information_schema.views v
                WHERE v.table_schema = target_schema
                  AND v.table_name  = 'rpt_pos_product') THEN
        cost_join := format(
            'LEFT JOIN %I.rpt_pos_product p ON p.branch_id = o.branch_id AND p."productId" = d."productId"',
            target_schema);
        cost_expr := 'COALESCE(p."bPrice", 0)';
    ELSE
        cost_join := '';
        cost_expr := '0';
    END IF;

    EXECUTE format($fmt$
        INSERT INTO %I.rpt_fact_sales_line_daily (
            company_id, branch_id, sale_date, product_id, product_name,
            payment_type, cashier, order_count, line_count, quantity,
            gross_amount, discount_amount, net_amount, cost_amount,
            margin_amount, bounced_quantity, refreshed_at)
        SELECT %s::int                                          AS company_id,
               o.branch_id,
               o.order_date                                     AS sale_date,
               d."productId"                                    AS product_id,
               MIN(d."itemName")                                AS product_name,
               o.payment_type,
               o."salesUser"                                    AS cashier,
               COUNT(DISTINCT o."orderId")                      AS order_count,
               COUNT(*)                                         AS line_count,
               COALESCE(SUM(d.quantity), 0)::numeric(19,4)      AS quantity,
               COALESCE(SUM(d.total), 0)::numeric(19,4)         AS gross_amount,
               -- Header discount apportioned across the order's lines by value,
               -- so summing the fact reproduces the header total exactly.
               COALESCE(SUM(
                   CASE WHEN o.gross_amount > 0
                        THEN o.discount_amount * (COALESCE(d.total,0)::numeric / o.gross_amount)
                        ELSE 0 END), 0)::numeric(19,4)          AS discount_amount,
               COALESCE(SUM(
                   COALESCE(d.total,0)
                   - CASE WHEN o.gross_amount > 0
                          THEN o.discount_amount * (COALESCE(d.total,0)::numeric / o.gross_amount)
                          ELSE 0 END), 0)::numeric(19,4)        AS net_amount,
               COALESCE(SUM(COALESCE(d.quantity,0) * %s), 0)::numeric(19,4)
                                                                AS cost_amount,
               (COALESCE(SUM(
                   COALESCE(d.total,0)
                   - CASE WHEN o.gross_amount > 0
                          THEN o.discount_amount * (COALESCE(d.total,0)::numeric / o.gross_amount)
                          ELSE 0 END), 0)
                - COALESCE(SUM(COALESCE(d.quantity,0) * %s), 0))::numeric(19,4)
                                                                AS margin_amount,
               COALESCE(SUM(COALESCE(d."bouncedBack", 0)), 0)::numeric(19,4)
                                                                AS bounced_quantity,
               NOW()
          FROM %I.rpt_sales_order o
          JOIN %I.rpt_sales_order_line d
            ON d.branch_id = o.branch_id
           AND d."orderId" = o."orderId"
          %s
         WHERE o.order_date BETWEEN $1 AND $2
         GROUP BY o.branch_id, o.order_date, d."productId", o.payment_type, o."salesUser"
    $fmt$, target_schema, target_company_id, cost_expr, cost_expr,
           target_schema, target_schema, cost_join)
    USING window_from, window_to;

    GET DIAGNOSTICS written = ROW_COUNT;

    -- Surface any payment type the map does not know about, so tender mix never
    -- silently collapses new values into 'other'.
    EXECUTE format($fmt$
        SELECT public.rpt_record_unmapped_payment_type(%s, o."orderType", COUNT(*))
          FROM %I.rpt_sales_order o
         WHERE o.order_date BETWEEN $1 AND $2
           AND o.payment_type = 'other'
           AND COALESCE(btrim(o."orderType"), '') <> ''
         GROUP BY o."orderType"
    $fmt$, target_company_id, target_schema)
    USING window_from, window_to;

    INSERT INTO public.rpt_fact_watermark AS w
        (company_id, fact_name, last_refreshed_at, refreshed_from, refreshed_to, rows_written, last_status)
    VALUES (target_company_id, 'rpt_fact_sales_line_daily', NOW(), window_from, window_to, written, 'ok')
    ON CONFLICT (company_id, fact_name) DO UPDATE
    SET last_refreshed_at = NOW(),
        refreshed_from    = EXCLUDED.refreshed_from,
        refreshed_to      = EXCLUDED.refreshed_to,
        rows_written      = EXCLUDED.rows_written,
        last_status       = 'ok',
        last_error        = NULL;

    RETURN written;
END;
$$ LANGUAGE plpgsql;

-- =====================================================================
-- Refresh: general ledger fact for a date window.
-- =====================================================================
CREATE OR REPLACE FUNCTION public.rpt_refresh_fact_gl_daily(
    target_schema     TEXT,
    target_company_id INTEGER,
    window_from       DATE,
    window_to         DATE)
RETURNS BIGINT AS $$
DECLARE
    written BIGINT := 0;
BEGIN
    IF target_schema IS NULL OR target_schema !~ '^c_[0-9]+$' THEN
        RAISE EXCEPTION 'Invalid tenant schema: %', target_schema;
    END IF;

    EXECUTE format(
        'DELETE FROM %I.rpt_fact_gl_daily WHERE gl_date BETWEEN $1 AND $2',
        target_schema) USING window_from, window_to;

    -- Only posted entries. Draft journals must never move a report number.
    EXECUTE format($fmt$
        INSERT INTO %I.rpt_fact_gl_daily (
            company_id, branch_id, gl_date, account_id, account_code, account_type,
            debit_amount, credit_amount, natural_amount, line_count, refreshed_at)
        SELECT g.company_id,
               g.branch_id,
               g.gl_date,
               g.account_id,
               MIN(g.account_code),
               MIN(g.account_type),
               COALESCE(SUM(g.debit_amount), 0)::numeric(19,4),
               COALESCE(SUM(g.credit_amount), 0)::numeric(19,4),
               COALESCE(SUM(g.natural_amount), 0)::numeric(19,4),
               COUNT(*),
               NOW()
          FROM %I.rpt_gl_line g
         WHERE g.gl_date BETWEEN $1 AND $2
           AND g.entry_status = 'posted'
         GROUP BY g.company_id, g.branch_id, g.gl_date, g.account_id
    $fmt$, target_schema, target_schema)
    USING window_from, window_to;

    GET DIAGNOSTICS written = ROW_COUNT;

    INSERT INTO public.rpt_fact_watermark AS w
        (company_id, fact_name, last_refreshed_at, refreshed_from, refreshed_to, rows_written, last_status)
    VALUES (target_company_id, 'rpt_fact_gl_daily', NOW(), window_from, window_to, written, 'ok')
    ON CONFLICT (company_id, fact_name) DO UPDATE
    SET last_refreshed_at = NOW(),
        refreshed_from    = EXCLUDED.refreshed_from,
        refreshed_to      = EXCLUDED.refreshed_to,
        rows_written      = EXCLUDED.rows_written,
        last_status       = 'ok',
        last_error        = NULL;

    RETURN written;
END;
$$ LANGUAGE plpgsql;

-- =====================================================================
-- Refresh: stock movement fact for a date window.
--
-- Reads the modern ledger only. inventory_stock_ledger is the authoritative
-- movement record; the legacy "InventoryTransactions_<b>" purchases are
-- reported through rpt_purchase_transaction and are not double-counted here.
-- =====================================================================
CREATE OR REPLACE FUNCTION public.rpt_refresh_fact_stock_move_daily(
    target_schema     TEXT,
    target_company_id INTEGER,
    window_from       DATE,
    window_to         DATE)
RETURNS BIGINT AS $$
DECLARE
    written BIGINT := 0;
    qty_col TEXT;
    ts_col  TEXT;
BEGIN
    IF target_schema IS NULL OR target_schema !~ '^c_[0-9]+$' THEN
        RAISE EXCEPTION 'Invalid tenant schema: %', target_schema;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM information_schema.views v
                    WHERE v.table_schema = target_schema
                      AND v.table_name  = 'rpt_stock_ledger') THEN
        RETURN 0;
    END IF;

    -- inventory_stock_ledger has evolved across V34/V36/V153; probe for the
    -- quantity and timestamp column names rather than assuming one shape.
    SELECT c.column_name INTO qty_col
      FROM information_schema.columns c
     WHERE c.table_schema = target_schema
       AND c.table_name   = 'rpt_stock_ledger'
       AND c.column_name IN ('quantity_delta', 'quantity', 'qty_delta', 'qty')
     ORDER BY array_position(
         ARRAY['quantity_delta','quantity','qty_delta','qty'], c.column_name)
     LIMIT 1;

    SELECT c.column_name INTO ts_col
      FROM information_schema.columns c
     WHERE c.table_schema = target_schema
       AND c.table_name   = 'rpt_stock_ledger'
       AND c.column_name IN ('occurred_at', 'created_at', 'movement_time', 'time')
     ORDER BY array_position(
         ARRAY['occurred_at','created_at','movement_time','time'], c.column_name)
     LIMIT 1;

    IF qty_col IS NULL OR ts_col IS NULL THEN
        INSERT INTO public.rpt_fact_watermark AS w
            (company_id, fact_name, last_refreshed_at, refreshed_from, refreshed_to, rows_written, last_status, last_error)
        VALUES (target_company_id, 'rpt_fact_stock_move_daily', NOW(), window_from, window_to, 0, 'skipped',
                'Could not resolve quantity/timestamp columns on rpt_stock_ledger')
        ON CONFLICT (company_id, fact_name) DO UPDATE
        SET last_refreshed_at = NOW(), last_status = 'skipped', last_error = EXCLUDED.last_error;
        RETURN 0;
    END IF;

    EXECUTE format(
        'DELETE FROM %I.rpt_fact_stock_move_daily WHERE move_date BETWEEN $1 AND $2',
        target_schema) USING window_from, window_to;

    EXECUTE format($fmt$
        INSERT INTO %I.rpt_fact_stock_move_daily (
            company_id, branch_id, move_date, product_id, move_type,
            qty_in, qty_out, value_in, value_out, move_count, refreshed_at)
        SELECT %s::int,
               l.branch_id,
               (l.%I)::date,
               l.product_id,
               COALESCE(l.movement_type, 'unknown'),
               COALESCE(SUM(GREATEST(l.%I, 0)), 0)::numeric(19,4),
               COALESCE(SUM(GREATEST(-l.%I, 0)), 0)::numeric(19,4),
               0::numeric(19,4),
               0::numeric(19,4),
               COUNT(*),
               NOW()
          FROM %I.rpt_stock_ledger l
         WHERE (l.%I)::date BETWEEN $1 AND $2
         GROUP BY l.branch_id, (l.%I)::date, l.product_id, COALESCE(l.movement_type, 'unknown')
    $fmt$, target_schema, target_company_id, ts_col, qty_col, qty_col, target_schema, ts_col, ts_col)
    USING window_from, window_to;

    GET DIAGNOSTICS written = ROW_COUNT;

    INSERT INTO public.rpt_fact_watermark AS w
        (company_id, fact_name, last_refreshed_at, refreshed_from, refreshed_to, rows_written, last_status)
    VALUES (target_company_id, 'rpt_fact_stock_move_daily', NOW(), window_from, window_to, written, 'ok')
    ON CONFLICT (company_id, fact_name) DO UPDATE
    SET last_refreshed_at = NOW(),
        refreshed_from    = EXCLUDED.refreshed_from,
        refreshed_to      = EXCLUDED.refreshed_to,
        rows_written      = EXCLUDED.rows_written,
        last_status       = 'ok',
        last_error        = NULL;

    RETURN written;
END;
$$ LANGUAGE plpgsql;

-- =====================================================================
-- One call the job can make per tenant.
-- =====================================================================
CREATE OR REPLACE FUNCTION public.rpt_refresh_all_facts_for_tenant(
    target_schema     TEXT,
    target_company_id INTEGER,
    window_from       DATE,
    window_to         DATE)
RETURNS BIGINT AS $$
DECLARE
    total BIGINT := 0;
BEGIN
    total := total + public.rpt_refresh_fact_sales_line_daily(target_schema, target_company_id, window_from, window_to);
    total := total + public.rpt_refresh_fact_gl_daily(target_schema, target_company_id, window_from, window_to);
    total := total + public.rpt_refresh_fact_stock_move_daily(target_schema, target_company_id, window_from, window_to);
    RETURN total;
END;
$$ LANGUAGE plpgsql;

COMMENT ON FUNCTION public.rpt_refresh_all_facts_for_tenant(TEXT, INTEGER, DATE, DATE) IS
    'Refreshes every daily fact for one tenant over a date window. Idempotent; ReportFactRefreshJob calls this per tenant.';

-- ---------------------------------------------------------------------
-- Create the fact tables for every existing tenant.
--
-- Deliberately does NOT backfill history: a full rebuild across every tenant
-- inside a migration transaction is exactly how a deploy times out. The
-- ReportFactRefreshJob performs the initial backfill in bounded chunks after
-- startup, and the empty watermark row marks each tenant as pending.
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

        PERFORM public.ensure_reporting_facts_for_tenant(tenant_schema, company_record.id);

        INSERT INTO public.rpt_fact_watermark
            (company_id, fact_name, last_refreshed_at, refreshed_from, refreshed_to, rows_written, last_status, last_error)
        VALUES
            (company_record.id, 'rpt_fact_sales_line_daily', NOW(), CURRENT_DATE, CURRENT_DATE, 0, 'skipped', 'awaiting initial backfill'),
            (company_record.id, 'rpt_fact_gl_daily',         NOW(), CURRENT_DATE, CURRENT_DATE, 0, 'skipped', 'awaiting initial backfill'),
            (company_record.id, 'rpt_fact_stock_move_daily', NOW(), CURRENT_DATE, CURRENT_DATE, 0, 'skipped', 'awaiting initial backfill')
        ON CONFLICT (company_id, fact_name) DO NOTHING;
    END LOOP;
END;
$$;
