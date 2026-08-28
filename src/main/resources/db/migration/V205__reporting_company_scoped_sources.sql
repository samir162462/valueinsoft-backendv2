-- =====================================================================
-- Reporting Phase 2.4 (part 1) — company-keyed sources.
--
-- THE PROBLEM
-- Every source so far reads a tenant schema, and V198 enforces that with
-- `from_sql LIKE '%{{schema}}%'`. That check is the guarantee that a report
-- cannot read another tenant's data.
--
-- But the operations and integrity reports read PUBLIC tables that are keyed
-- by company_id rather than split by schema: rpt_fact_watermark,
-- rpt_payment_type_unmapped, report_execution_log, report_reconciliation_result,
-- and the drift detector from V194. Those have no {{schema}} to substitute.
--
-- THE FIX — a second, equally strict mode rather than a hole in the first
--   scope_mode = 'tenant'   from_sql MUST contain {{schema}}; the engine
--                           injects the branch predicate. Isolation comes from
--                           the schema.
--   scope_mode = 'company'  from_sql must NOT contain {{schema}}; the engine
--                           injects `company_column = :__scopeCompanyId`.
--                           Isolation comes from that predicate, which is why
--                           company_column is NOT NULL in this mode.
--
-- Neither mode can be satisfied by accident: the CHECK below requires the
-- matching column for whichever mode is declared, so a source that names
-- neither a schema nor a company column cannot be inserted at all.
-- =====================================================================

ALTER TABLE public.report_definition_source
    ADD COLUMN IF NOT EXISTS scope_mode TEXT NOT NULL DEFAULT 'tenant';

ALTER TABLE public.report_definition_source
    ADD COLUMN IF NOT EXISTS company_column TEXT;

COMMENT ON COLUMN public.report_definition_source.scope_mode IS
    'tenant = isolated by schema (from_sql contains {{schema}}); company = isolated by a company_id predicate the engine injects.';
COMMENT ON COLUMN public.report_definition_source.company_column IS
    'Qualified company_id column, required in company scope mode. This predicate IS the tenant boundary for public tables.';

-- branch_column only makes sense for tenant sources; the ops reports are
-- company-wide and have no branch dimension at all.
ALTER TABLE public.report_definition_source
    ALTER COLUMN branch_column DROP NOT NULL;

-- Replace the unconditional {{schema}} rule with a per-mode one. The old
-- constraint would reject every company-scoped source.
ALTER TABLE public.report_definition_source
    DROP CONSTRAINT IF EXISTS report_definition_source_schema_ck;

ALTER TABLE public.report_definition_source
    DROP CONSTRAINT IF EXISTS report_definition_source_scope_mode_ck;
ALTER TABLE public.report_definition_source
    ADD CONSTRAINT report_definition_source_scope_mode_ck
    CHECK (scope_mode IN ('tenant', 'company'));

ALTER TABLE public.report_definition_source
    DROP CONSTRAINT IF EXISTS report_definition_source_isolation_ck;
ALTER TABLE public.report_definition_source
    ADD CONSTRAINT report_definition_source_isolation_ck
    CHECK (
        (scope_mode = 'tenant'
            AND from_sql LIKE '%{{schema}}%'
            AND branch_column IS NOT NULL)
        OR
        (scope_mode = 'company'
            AND from_sql NOT LIKE '%{{schema}}%'
            AND company_column IS NOT NULL)
    );
