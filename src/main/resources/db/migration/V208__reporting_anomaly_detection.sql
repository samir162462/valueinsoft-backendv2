-- =====================================================================
-- Reporting Phase 3.1 — anomaly detection.
--
-- DETECTION IS STATISTICAL, NOT MODEL-DRIVEN
-- No LLM is involved in deciding what is abnormal. A flag has to be
-- reproducible — same input, same result — auditable, and cheap enough to run
-- nightly for every tenant. A model that "notices" something different each
-- time it runs cannot be acted on, and cannot be defended to a customer who
-- asks why their branch was flagged. Phase 3.3's narrative will EXPLAIN these
-- findings in prose; it will not produce them.
--
-- WHY MEDIAN AND MAD RATHER THAN MEAN AND STANDARD DEVIATION
-- Retail daily series are full of legitimate spikes — a holiday, a promotion,
-- one large trade-in. A mean and standard deviation are dragged around by
-- exactly those outliers, so the very days you want to catch inflate the
-- threshold that is supposed to catch them. Median and median-absolute-
-- deviation ignore them, which is the whole point of a robust statistic.
--
-- WHY SAME-WEEKDAY
-- A Friday in this market is not a Tuesday. Comparing Friday to the trailing
-- 30 days flags every Friday forever. The baseline is the median of the SAME
-- weekday over the trailing 8 weeks.
-- =====================================================================

CREATE TABLE IF NOT EXISTS public.report_anomaly (
    anomaly_id      BIGSERIAL   PRIMARY KEY,
    company_id      INTEGER     NOT NULL,
    branch_id       INTEGER,
    metric_key      TEXT        NOT NULL,
    observed_on     DATE        NOT NULL,
    actual_value    NUMERIC(19,4) NOT NULL,
    baseline_value  NUMERIC(19,4) NOT NULL,
    deviation       NUMERIC(19,4) NOT NULL,
    robust_score    NUMERIC(10,2) NOT NULL,
    direction       TEXT        NOT NULL,
    severity        TEXT        NOT NULL,
    method          TEXT        NOT NULL DEFAULT 'seasonal_mad',
    sample_size     INTEGER     NOT NULL DEFAULT 0,
    detected_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    acknowledged_at TIMESTAMPTZ,
    acknowledged_by VARCHAR(120),
    CONSTRAINT report_anomaly_company_fk
        FOREIGN KEY (company_id) REFERENCES public."Company" (id) ON DELETE CASCADE,
    CONSTRAINT report_anomaly_direction_ck CHECK (direction IN ('above', 'below')),
    CONSTRAINT report_anomaly_severity_ck  CHECK (severity IN ('info', 'warning', 'critical')),
    CONSTRAINT report_anomaly_method_ck    CHECK (method IN ('seasonal_mad', 'ratio_guardrail', 'rule', 'peer'))
);

COMMENT ON TABLE public.report_anomaly IS
    'Statistically detected outliers in daily KPI series. Deterministic: the same inputs always produce the same flags.';
COMMENT ON COLUMN public.report_anomaly.robust_score IS
    'Deviation expressed in MADs (median absolute deviations). Analogous to a z-score but not distorted by the outliers it is meant to find.';
COMMENT ON COLUMN public.report_anomaly.sample_size IS
    'How many prior same-weekday observations formed the baseline. A flag from three data points is not evidence, so the detector requires a minimum.';

-- One flag per metric per day per branch: re-running the detector updates
-- rather than piling up duplicates.
CREATE UNIQUE INDEX IF NOT EXISTS uq_report_anomaly_observation
    ON public.report_anomaly (company_id, COALESCE(branch_id, -1), metric_key, observed_on);

CREATE INDEX IF NOT EXISTS idx_report_anomaly_feed
    ON public.report_anomaly (company_id, detected_at DESC)
    WHERE acknowledged_at IS NULL;

-- =====================================================================
-- The detector.
--
-- Reads branch_daily_kpi (V125), which already holds one clean row per branch
-- per day — the reason this can be a single set-based statement rather than a
-- job that pulls rows into Java.
-- =====================================================================
CREATE OR REPLACE FUNCTION public.rpt_detect_anomalies(
    target_company_id INTEGER,
    target_date       DATE,
    lookback_weeks    INTEGER DEFAULT 8,
    min_samples       INTEGER DEFAULT 4,
    threshold_mads    NUMERIC DEFAULT 3.0)
RETURNS INTEGER AS $$
DECLARE
    inserted INTEGER := 0;
BEGIN
    WITH observations AS (
        -- Every metric is unpivoted into (metric_key, value) so one statement
        -- covers all of them; adding a metric later is one more VALUES row.
        --
        -- Column names are branch_daily_kpi's own (V125): business_date,
        -- sales_amount, orders_count, gross_profit_amount.
        --
        -- Rows the aggregator itself marked incomplete are excluded: a day
        -- that is short because the sync had not finished is a data gap, and
        -- flagging it as a business anomaly is a false alarm that teaches
        -- people to ignore the feed.
        SELECT k.branch_id, k.business_date, m.metric_key, m.value
          FROM public.branch_daily_kpi k
          CROSS JOIN LATERAL (VALUES
                ('net_sales',    k.sales_amount),
                ('order_count',  k.orders_count::numeric),
                ('gross_profit', k.gross_profit_amount)
          ) AS m(metric_key, value)
         WHERE k.company_id = target_company_id
           AND k.business_date <= target_date
           AND k.business_date >  target_date - (lookback_weeks * 7)
           AND k.data_quality_status = 'COMPLETE'
           AND k.is_branch_active
           AND m.value IS NOT NULL
    ),
    today AS (
        SELECT branch_id, metric_key, value AS actual
          FROM observations
         WHERE business_date = target_date
    ),
    history AS (
        -- Same weekday only, and excluding the day under test so it cannot
        -- pull its own baseline towards itself.
        SELECT o.branch_id, o.metric_key, o.value
          FROM observations o
         WHERE o.business_date < target_date
           AND EXTRACT(ISODOW FROM o.business_date) = EXTRACT(ISODOW FROM target_date)
    ),
    baseline AS (
        SELECT branch_id,
               metric_key,
               COUNT(*)                                                      AS sample_size,
               PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY value)            AS median_value
          FROM history
         GROUP BY branch_id, metric_key
    ),
    spread AS (
        -- MAD: the median of absolute deviations from the median.
        SELECT h.branch_id,
               h.metric_key,
               PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY ABS(h.value - b.median_value)) AS mad
          FROM history h
          JOIN baseline b ON b.branch_id = h.branch_id AND b.metric_key = h.metric_key
         GROUP BY h.branch_id, h.metric_key
    ),
    scored AS (
        SELECT t.branch_id,
               t.metric_key,
               t.actual,
               b.median_value,
               b.sample_size,
               (t.actual - b.median_value) AS deviation,
               CASE
                   -- A flat history has MAD = 0, which would divide by zero and
                   -- flag any change at all as infinitely abnormal. Fall back to
                   -- a proportional test against the median instead.
                   WHEN COALESCE(s.mad, 0) = 0 THEN
                        CASE WHEN COALESCE(b.median_value, 0) = 0 THEN 0
                             ELSE ABS(t.actual - b.median_value) / ABS(b.median_value) * 3.0
                        END
                   -- 1.4826 rescales MAD so the score is comparable to a
                   -- standard deviation for normally distributed data.
                   ELSE ABS(t.actual - b.median_value) / (s.mad * 1.4826)
               END AS robust_score
          FROM today t
          JOIN baseline b ON b.branch_id = t.branch_id AND b.metric_key = t.metric_key
          LEFT JOIN spread s ON s.branch_id = t.branch_id AND s.metric_key = t.metric_key
         WHERE b.sample_size >= min_samples
    )
    INSERT INTO public.report_anomaly
        (company_id, branch_id, metric_key, observed_on, actual_value, baseline_value,
         deviation, robust_score, direction, severity, method, sample_size)
    SELECT target_company_id,
           -- branch_daily_kpi keys are BIGINT; report_anomaly uses INTEGER to
           -- match "Branch"."branchId". Cast explicitly rather than relying on
           -- an implicit assignment cast.
           branch_id::integer,
           metric_key,
           target_date,
           actual,
           median_value,
           deviation,
           LEAST(robust_score, 99.99),
           CASE WHEN deviation >= 0 THEN 'above' ELSE 'below' END,
           CASE WHEN robust_score >= threshold_mads * 2 THEN 'critical'
                WHEN robust_score >= threshold_mads     THEN 'warning'
                ELSE 'info' END,
           'seasonal_mad',
           sample_size
      FROM scored
     WHERE robust_score >= threshold_mads
    ON CONFLICT (company_id, COALESCE(branch_id, -1), metric_key, observed_on) DO UPDATE
    SET actual_value   = EXCLUDED.actual_value,
        baseline_value = EXCLUDED.baseline_value,
        deviation      = EXCLUDED.deviation,
        robust_score   = EXCLUDED.robust_score,
        direction      = EXCLUDED.direction,
        severity       = EXCLUDED.severity,
        sample_size    = EXCLUDED.sample_size,
        detected_at    = NOW();

    GET DIAGNOSTICS inserted = ROW_COUNT;
    RETURN inserted;
END;
$$ LANGUAGE plpgsql;

COMMENT ON FUNCTION public.rpt_detect_anomalies(INTEGER, DATE, INTEGER, INTEGER, NUMERIC) IS
    'Flags same-weekday outliers in branch_daily_kpi using median + MAD. Idempotent for a given company and date.';
