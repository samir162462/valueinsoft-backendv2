-- =====================================================================
-- Reporting Phase 0.1 — canonical payment types.
--
-- WHY THIS EXISTS
-- "PosOrder_<b>"."orderType" is free text (VARCHAR(10), typed by whatever the
-- POS sent). Today the only authority that normalizes it is the Java class
-- Service/finance/PaymentTypeClassifier, which exact-matches a lowercased,
-- trimmed value against four literal sets. That works inside one service, but
-- reporting needs the same classification *inside SQL* — tender mix, cash
-- closing, AR exposure and the sales fact table all depend on it, and none of
-- them can call Java per row.
--
-- This migration makes the mapping a first-class, auditable table, seeded to
-- mirror PaymentTypeClassifier byte-for-byte, plus a resolver function and a
-- view that surfaces raw values nobody has mapped yet.
--
-- INVARIANT: public.rpt_payment_type_map and PaymentTypeClassifier must agree.
-- A unit test should assert that every literal in the Java sets exists here
-- with the same category, and vice versa.
-- =====================================================================

CREATE TABLE IF NOT EXISTS public.rpt_payment_type_map (
    raw_value_lower  TEXT        NOT NULL,
    canonical_type   TEXT        NOT NULL,
    is_cash_like     BOOLEAN     NOT NULL DEFAULT FALSE,
    settles_at_sale  BOOLEAN     NOT NULL DEFAULT TRUE,
    display_order    INTEGER     NOT NULL DEFAULT 100,
    source           TEXT        NOT NULL DEFAULT 'seed',
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT rpt_payment_type_map_pk PRIMARY KEY (raw_value_lower),
    CONSTRAINT rpt_payment_type_map_canonical_ck
        CHECK (canonical_type IN ('cash', 'card', 'wallet', 'receivable', 'other')),
    CONSTRAINT rpt_payment_type_map_source_ck
        CHECK (source IN ('seed', 'admin', 'auto')),
    CONSTRAINT rpt_payment_type_map_raw_lower_ck
        CHECK (raw_value_lower = lower(btrim(raw_value_lower)))
);

COMMENT ON TABLE public.rpt_payment_type_map IS
    'SQL-side authority for normalizing free-text order payment types. Mirrors Service/finance/PaymentTypeClassifier; the two must not diverge.';
COMMENT ON COLUMN public.rpt_payment_type_map.is_cash_like IS
    'True when the tender lands in the physical till and therefore belongs in shift variance calculations.';
COMMENT ON COLUMN public.rpt_payment_type_map.settles_at_sale IS
    'False for receivable tenders, which create an AR open item instead of settling immediately.';

DROP TRIGGER IF EXISTS trg_rpt_payment_type_map_set_updated_at ON public.rpt_payment_type_map;
CREATE TRIGGER trg_rpt_payment_type_map_set_updated_at
BEFORE UPDATE ON public.rpt_payment_type_map
FOR EACH ROW
EXECUTE PROCEDURE valueinsoft_set_updated_at();

-- ---------------------------------------------------------------------
-- Seed: exactly the literals in PaymentTypeClassifier, same categories.
-- ---------------------------------------------------------------------
INSERT INTO public.rpt_payment_type_map AS m
    (raw_value_lower, canonical_type, is_cash_like, settles_at_sale, display_order, source)
VALUES
    -- CASH
    ('cash',            'cash',       TRUE,  TRUE,  10, 'seed'),
    ('direct',          'cash',       TRUE,  TRUE,  10, 'seed'),
    ('dirict',          'cash',       TRUE,  TRUE,  10, 'seed'),
    ('cash payment',    'cash',       TRUE,  TRUE,  10, 'seed'),
    ('direct payment',  'cash',       TRUE,  TRUE,  10, 'seed'),
    ('مباشر',           'cash',       TRUE,  TRUE,  10, 'seed'),
    -- CARD
    ('card',            'card',       FALSE, TRUE,  20, 'seed'),
    ('visa',            'card',       FALSE, TRUE,  20, 'seed'),
    ('master',          'card',       FALSE, TRUE,  20, 'seed'),
    ('mastercard',      'card',       FALSE, TRUE,  20, 'seed'),
    ('visa card',       'card',       FALSE, TRUE,  20, 'seed'),
    ('master card',     'card',       FALSE, TRUE,  20, 'seed'),
    ('card payment',    'card',       FALSE, TRUE,  20, 'seed'),
    -- WALLET
    ('wallet',          'wallet',     FALSE, TRUE,  30, 'seed'),
    ('mobile_wallet',   'wallet',     FALSE, TRUE,  30, 'seed'),
    ('mobile wallet',   'wallet',     FALSE, TRUE,  30, 'seed'),
    ('instapay',        'wallet',     FALSE, TRUE,  30, 'seed'),
    ('vodafone',        'wallet',     FALSE, TRUE,  30, 'seed'),
    ('vodafone cash',   'wallet',     FALSE, TRUE,  30, 'seed'),
    -- RECEIVABLE
    ('credit',          'receivable', FALSE, FALSE, 40, 'seed'),
    ('later',           'receivable', FALSE, FALSE, 40, 'seed'),
    ('debt',            'receivable', FALSE, FALSE, 40, 'seed'),
    ('receivable',      'receivable', FALSE, FALSE, 40, 'seed'),
    ('on account',      'receivable', FALSE, FALSE, 40, 'seed'),
    ('on_account',      'receivable', FALSE, FALSE, 40, 'seed')
ON CONFLICT (raw_value_lower) DO UPDATE
SET canonical_type  = EXCLUDED.canonical_type,
    is_cash_like    = EXCLUDED.is_cash_like,
    settles_at_sale = EXCLUDED.settles_at_sale,
    display_order   = EXCLUDED.display_order,
    updated_at      = NOW()
WHERE m.source = 'seed';   -- never clobber admin overrides

CREATE INDEX IF NOT EXISTS idx_rpt_payment_type_map_canonical
    ON public.rpt_payment_type_map (canonical_type, display_order);

-- ---------------------------------------------------------------------
-- Resolver. Unmapped values fall through to 'other' exactly like
-- PaymentTypeClassifier.Category.OTHER, so a new POS tender never breaks a
-- report — it just shows up in the unmapped view below.
-- ---------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.rpt_canonical_payment_type(raw_value TEXT)
RETURNS TEXT AS $$
    SELECT COALESCE(
        (SELECT m.canonical_type
           FROM public.rpt_payment_type_map m
          WHERE m.raw_value_lower = lower(btrim(COALESCE(raw_value, '')))),
        'other');
$$ LANGUAGE sql STABLE;

-- Deliberately STABLE, not IMMUTABLE: the function reads a table, so an
-- expression index over it would silently go stale the moment an admin adds a
-- mapping. Reports that need the canonical type on the hot path read the
-- materialized `payment_type` column on rpt_fact_sales_line_daily (V197)
-- instead of calling this per row.
COMMENT ON FUNCTION public.rpt_canonical_payment_type(TEXT) IS
    'Normalizes a raw order payment type to cash/card/wallet/receivable/other. STABLE — do not use in expression indexes; use the materialized fact column.';

CREATE OR REPLACE FUNCTION public.rpt_payment_type_is_cash_like(raw_value TEXT)
RETURNS BOOLEAN AS $$
    SELECT COALESCE(
        (SELECT m.is_cash_like
           FROM public.rpt_payment_type_map m
          WHERE m.raw_value_lower = lower(btrim(COALESCE(raw_value, '')))),
        FALSE);
$$ LANGUAGE sql STABLE;

-- ---------------------------------------------------------------------
-- Unmapped-value surface.
--
-- Populated by the fact refresh job (V197) whenever it meets a raw value with
-- no mapping, so operations can classify it before it distorts tender mix.
-- Kept as a table rather than a scan-everything view because the raw values
-- live in per-branch tables across every tenant schema.
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.rpt_payment_type_unmapped (
    company_id      INTEGER     NOT NULL,
    raw_value_lower TEXT        NOT NULL,
    occurrences     BIGINT      NOT NULL DEFAULT 0,
    first_seen_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_seen_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    resolved_at     TIMESTAMPTZ,
    CONSTRAINT rpt_payment_type_unmapped_pk PRIMARY KEY (company_id, raw_value_lower)
);

COMMENT ON TABLE public.rpt_payment_type_unmapped IS
    'Raw order payment types seen in tenant data with no row in rpt_payment_type_map. Feeds the ops.data_integrity report.';

CREATE INDEX IF NOT EXISTS idx_rpt_payment_type_unmapped_open
    ON public.rpt_payment_type_unmapped (last_seen_at DESC)
    WHERE resolved_at IS NULL;

-- Recorder used by the refresh job; upserts and keeps a running count.
CREATE OR REPLACE FUNCTION public.rpt_record_unmapped_payment_type(
    target_company_id INTEGER,
    raw_value         TEXT,
    seen_count        BIGINT DEFAULT 1)
RETURNS VOID AS $$
DECLARE
    normalized TEXT := lower(btrim(COALESCE(raw_value, '')));
BEGIN
    IF normalized = '' THEN
        RETURN;
    END IF;

    IF EXISTS (SELECT 1 FROM public.rpt_payment_type_map m WHERE m.raw_value_lower = normalized) THEN
        RETURN;
    END IF;

    INSERT INTO public.rpt_payment_type_unmapped AS u
        (company_id, raw_value_lower, occurrences)
    VALUES (target_company_id, normalized, seen_count)
    ON CONFLICT (company_id, raw_value_lower) DO UPDATE
    SET occurrences  = u.occurrences + EXCLUDED.occurrences,
        last_seen_at = NOW(),
        resolved_at  = NULL;
END;
$$ LANGUAGE plpgsql;
