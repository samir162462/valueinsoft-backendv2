CREATE OR REPLACE FUNCTION public.ensure_standard_finance_fiscal_period(
    target_company_id INTEGER,
    target_posting_date DATE,
    target_currency_code TEXT DEFAULT NULL
)
RETURNS UUID
LANGUAGE plpgsql
AS $$
DECLARE
    resolved_period_id UUID;
    resolved_year_id UUID;
    resolved_year_start DATE;
    resolved_year_end DATE;
    resolved_currency_code VARCHAR(3);
    standard_year_start DATE;
    standard_year_end DATE;
BEGIN
    IF target_company_id IS NULL OR target_company_id <= 0 OR target_posting_date IS NULL THEN
        RETURN NULL;
    END IF;

    -- Serialize bootstrap attempts for one company while keeping other tenants independent.
    PERFORM pg_advisory_xact_lock(218, target_company_id);

    SELECT fiscal_period_id
    INTO resolved_period_id
    FROM public.finance_fiscal_period
    WHERE company_id = target_company_id
      AND start_date <= target_posting_date
      AND end_date >= target_posting_date
      AND status IN ('open', 'soft_locked')
    ORDER BY CASE WHEN status = 'open' THEN 0 ELSE 1 END, start_date DESC
    LIMIT 1;

    IF resolved_period_id IS NOT NULL THEN
        RETURN resolved_period_id;
    END IF;

    -- A configured period remains authoritative. Never bypass planned or hard-closed periods.
    IF EXISTS (
        SELECT 1
        FROM public.finance_fiscal_period
        WHERE company_id = target_company_id
          AND start_date <= target_posting_date
          AND end_date >= target_posting_date
    ) THEN
        RETURN NULL;
    END IF;

    SELECT fiscal_year_id, start_date, end_date
    INTO resolved_year_id, resolved_year_start, resolved_year_end
    FROM public.finance_fiscal_year
    WHERE company_id = target_company_id
      AND start_date <= target_posting_date
      AND end_date >= target_posting_date
      AND status IN ('planned', 'open')
    ORDER BY CASE WHEN status = 'open' THEN 0 ELSE 1 END, start_date DESC
    LIMIT 1
    FOR UPDATE;

    IF resolved_year_id IS NOT NULL THEN
        -- Do not fill gaps in a custom calendar; auto-create only when the year has no periods.
        IF EXISTS (
            SELECT 1
            FROM public.finance_fiscal_period
            WHERE company_id = target_company_id
              AND fiscal_year_id = resolved_year_id
        ) THEN
            RETURN NULL;
        END IF;

        UPDATE public.finance_fiscal_year
        SET status = 'open'
        WHERE company_id = target_company_id
          AND fiscal_year_id = resolved_year_id
          AND status = 'planned';
    ELSE
        -- Closed, closing, or archived years must not be reopened implicitly.
        IF EXISTS (
            SELECT 1
            FROM public.finance_fiscal_year
            WHERE company_id = target_company_id
              AND start_date <= target_posting_date
              AND end_date >= target_posting_date
        ) THEN
            RETURN NULL;
        END IF;

        standard_year_start := make_date(EXTRACT(YEAR FROM target_posting_date)::INTEGER, 1, 1);
        standard_year_end := make_date(EXTRACT(YEAR FROM target_posting_date)::INTEGER, 12, 31);

        -- Respect every existing non-archived custom fiscal-year boundary.
        IF EXISTS (
            SELECT 1
            FROM public.finance_fiscal_year
            WHERE company_id = target_company_id
              AND status <> 'archived'
              AND start_date <= standard_year_end
              AND end_date >= standard_year_start
        ) THEN
            RETURN NULL;
        END IF;

        resolved_currency_code := UPPER(BTRIM(COALESCE(target_currency_code, '')));
        IF resolved_currency_code !~ '^[A-Z]{3}$' THEN
            SELECT UPPER(BTRIM(COALESCE(currency, '')))
            INTO resolved_currency_code
            FROM public."Company"
            WHERE id = target_company_id;
        END IF;
        IF resolved_currency_code !~ '^[A-Z]{3}$' THEN
            resolved_currency_code := 'EGP';
        END IF;

        -- Avoid failing the whole migration on an unusual archived/custom year that reused this label.
        IF EXISTS (
            SELECT 1
            FROM public.finance_fiscal_year
            WHERE company_id = target_company_id
              AND name = 'Standard FY ' || EXTRACT(YEAR FROM target_posting_date)::INTEGER
        ) THEN
            RETURN NULL;
        END IF;

        INSERT INTO public.finance_fiscal_year (
            company_id,
            name,
            start_date,
            end_date,
            base_currency_code,
            status
        )
        VALUES (
            target_company_id,
            'Standard FY ' || EXTRACT(YEAR FROM target_posting_date)::INTEGER,
            standard_year_start,
            standard_year_end,
            resolved_currency_code,
            'open'
        )
        RETURNING fiscal_year_id, start_date, end_date
        INTO resolved_year_id, resolved_year_start, resolved_year_end;
    END IF;

    INSERT INTO public.finance_fiscal_period (
        company_id,
        fiscal_year_id,
        period_number,
        name,
        start_date,
        end_date,
        status
    )
    VALUES (
        target_company_id,
        resolved_year_id,
        1,
        'Standard ' || EXTRACT(YEAR FROM target_posting_date)::INTEGER,
        resolved_year_start,
        resolved_year_end,
        'open'
    )
    RETURNING fiscal_period_id INTO resolved_period_id;

    RETURN resolved_period_id;
END;
$$;

COMMENT ON FUNCTION public.ensure_standard_finance_fiscal_period(INTEGER, DATE, TEXT) IS
    'Returns an existing postable period or creates one open standard period through year end only when no configured calendar blocks the date.';

-- Existing companies with no current fiscal calendar become operational immediately.
SELECT public.ensure_standard_finance_fiscal_period(
    company.id,
    CURRENT_DATE,
    company.currency
)
FROM public."Company" company;
