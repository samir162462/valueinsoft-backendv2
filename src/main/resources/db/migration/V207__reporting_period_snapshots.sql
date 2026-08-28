-- =====================================================================
-- Reporting Phase 2.1 — period-locked snapshots.
--
-- THE PROBLEM
-- Running last month's P&L today can return different numbers than running it
-- last week, because a late journal, a back-dated offline order, or a
-- correction landed in between. For an operational dashboard that is correct
-- behaviour. For a statement that was printed, signed and filed, it is not:
-- the document and the system now disagree and nobody can tell which moved.
--
-- THE RULE
-- Once every fiscal period a report covers is `hard_closed`, that report's
-- result for that window is frozen. First run computes and stores it; every
-- run after that serves the stored copy. Open or soft-locked periods are
-- always computed live — a period that can still receive postings has no
-- business being cached.
--
-- WHY `hard_closed` AND NOT `soft_locked`
-- V49 models four states: planned, open, soft_locked, hard_closed. Only the
-- last one guarantees no further postings, and V139 backs it with journal
-- immutability triggers. Freezing at soft_locked would cache a number that can
-- still legitimately change.
-- =====================================================================

CREATE TABLE IF NOT EXISTS public.report_snapshot (
    snapshot_id     BIGSERIAL   PRIMARY KEY,
    company_id      INTEGER     NOT NULL,
    report_key      TEXT        NOT NULL,
    definition_version INTEGER  NOT NULL,
    period_start    DATE        NOT NULL,
    period_end      DATE        NOT NULL,
    scope_hash      VARCHAR(64) NOT NULL,
    filter_hash     VARCHAR(64) NOT NULL,
    payload         JSONB       NOT NULL,
    row_count       INTEGER     NOT NULL DEFAULT 0,
    generated_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    generated_by    VARCHAR(120),
    CONSTRAINT report_snapshot_company_fk
        FOREIGN KEY (company_id) REFERENCES public."Company" (id) ON DELETE CASCADE,
    CONSTRAINT report_snapshot_report_fk
        FOREIGN KEY (report_key) REFERENCES public.report_definition (report_key)
        ON UPDATE CASCADE ON DELETE CASCADE,
    CONSTRAINT report_snapshot_payload_ck CHECK (jsonb_typeof(payload) = 'object'),
    CONSTRAINT report_snapshot_window_ck CHECK (period_start <= period_end)
);

COMMENT ON TABLE public.report_snapshot IS
    'Frozen results for windows whose fiscal periods are all hard_closed. Re-running a closed period returns the stored numbers, so a printed statement never disagrees with the system.';
COMMENT ON COLUMN public.report_snapshot.definition_version IS
    'Part of the identity. Changing a report''s columns or SQL produces a different report, so it must not silently reuse the old snapshot.';
COMMENT ON COLUMN public.report_snapshot.scope_hash IS
    'Hash of the effective branch scope. A branch manager and an owner asking for the same period get genuinely different answers and must not share a snapshot.';

-- Identity is the full question asked, not just the report and dates:
-- definition version, branch scope and filters all change the answer.
CREATE UNIQUE INDEX IF NOT EXISTS uq_report_snapshot_identity
    ON public.report_snapshot
       (company_id, report_key, definition_version, period_start, period_end, scope_hash, filter_hash);

CREATE INDEX IF NOT EXISTS idx_report_snapshot_lookup
    ON public.report_snapshot (company_id, report_key, generated_at DESC);

-- ---------------------------------------------------------------------
-- Is every fiscal period touching this window hard-closed?
--
-- Returns FALSE when the window extends beyond the defined calendar: a range
-- running into next month is not closed just because the months it does cover
-- are. Also FALSE when the company has no fiscal calendar at all, which is the
-- safe answer — no calendar means nothing can be proven closed.
-- ---------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.rpt_period_is_closed(
    target_company_id INTEGER,
    window_start      DATE,
    window_end        DATE)
RETURNS BOOLEAN AS $$
DECLARE
    open_periods   INTEGER;
    covered_from   DATE;
    covered_to     DATE;
BEGIN
    IF window_start IS NULL OR window_end IS NULL OR window_start > window_end THEN
        RETURN FALSE;
    END IF;

    -- Any overlapping period that is not hard_closed disqualifies the window.
    SELECT COUNT(*) INTO open_periods
      FROM public.finance_fiscal_period p
     WHERE p.company_id = target_company_id
       AND p.start_date <= window_end
       AND p.end_date   >= window_start
       AND p.status <> 'hard_closed';

    IF open_periods > 0 THEN
        RETURN FALSE;
    END IF;

    -- And the closed periods must actually span the whole window; a gap means
    -- part of the range is outside the calendar and therefore unproven.
    SELECT MIN(p.start_date), MAX(p.end_date)
      INTO covered_from, covered_to
      FROM public.finance_fiscal_period p
     WHERE p.company_id = target_company_id
       AND p.status = 'hard_closed'
       AND p.start_date <= window_end
       AND p.end_date   >= window_start;

    IF covered_from IS NULL THEN
        RETURN FALSE;
    END IF;

    RETURN covered_from <= window_start AND covered_to >= window_end;
END;
$$ LANGUAGE plpgsql STABLE;

COMMENT ON FUNCTION public.rpt_period_is_closed(INTEGER, DATE, DATE) IS
    'TRUE only when every fiscal period overlapping the window is hard_closed AND the closed periods fully cover it.';
