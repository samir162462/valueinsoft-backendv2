-- =====================================================================
-- Reporting Phase 3.3 — the narrative layer.
--
-- THE RULE THIS SCHEMA EXISTS TO ENFORCE
-- Statistics detect, the language model explains. Every figure a narrative is
-- allowed to mention is computed in Java/SQL first and handed to the model as
-- a closed set of facts. The model's only job is to turn those facts into a
-- sentence a branch manager will actually read.
--
-- That is not a stylistic preference. A model that is free to do arithmetic
-- will occasionally do it wrong, and a wrong number carrying the authority of
-- the accounting system is worse than no narrative at all — the whole point of
-- this product is that the numbers can be trusted. So:
--
--   * facts_json  is the input the model saw, stored verbatim
--   * body        is the prose it produced
--   * generator   records WHICH path produced it — 'ai' or 'rule'
--   * guard_status records whether the output survived numeric verification
--
-- Storing facts_json alongside the prose is what makes the claim auditable
-- after the fact. When somebody disputes a narrative six weeks later, we can
-- show exactly which numbers it was given.
--
-- WHY A TABLE RATHER THAN ONLY ai_insight_cache
-- ai_insight_cache is a 24h TTL cache keyed by a hash; entries expire and are
-- overwritten. A narrative attached to a closed accounting period is a record,
-- not a cache entry. This table keeps them; the cache stays in front of it for
-- the hot path.
-- =====================================================================

-- ---------------------------------------------------------------------
-- Capability. Deliberately separate from reports.*.view: seeing a report and
-- being shown an AI interpretation of it are different permissions. Narrative
-- generation also costs money per call, so an operator needs to be able to
-- grant the reports without granting the spend.
-- ---------------------------------------------------------------------
INSERT INTO public.platform_capabilities
    (capability_key, module_id, resource, action, scope_type, status, description)
VALUES
    ('reports.narrative.view', 'reporting', 'report_narrative', 'view', 'company', 'active',
     'Generate and read AI narrative summaries of report results.')
ON CONFLICT (capability_key) DO UPDATE
SET module_id   = EXCLUDED.module_id,
    resource    = EXCLUDED.resource,
    action      = EXCLUDED.action,
    scope_type  = EXCLUDED.scope_type,
    status      = EXCLUDED.status,
    description = EXCLUDED.description,
    updated_at  = NOW();

-- Role IDs and scope types must match public.role_definitions (V7) and the
-- reporting grants in V199 exactly. The seeded platform roles are: Owner,
-- BranchManager, Cashier, InventoryClerk, Accountant, SupportAdmin — there is
-- no generic "Manager", and role_grants has an FK that will reject one.
--
-- Scope type per role mirrors V199's reports.catalog.view grants: Owner and
-- Accountant company-wide, BranchManager at branch scope. A narrative must
-- never be broader than the data the reader is entitled to, and granting a
-- branch manager company scope here would be exactly that.
--
-- Cashier and InventoryClerk are omitted deliberately rather than by oversight:
-- neither has reports.catalog.view, so a narrative grant would be dead weight.
INSERT INTO public.role_grants (role_id, capability_key, scope_type, grant_mode, grant_version)
VALUES
    ('Owner',         'reports.narrative.view', 'company',      'allow', 'v1'),
    ('Accountant',    'reports.narrative.view', 'company',      'allow', 'v1'),
    ('BranchManager', 'reports.narrative.view', 'branch',       'allow', 'v1'),
    ('SupportAdmin',  'reports.narrative.view', 'global_admin', 'allow', 'v1')
ON CONFLICT (role_id, capability_key, scope_type) DO UPDATE
SET grant_mode = EXCLUDED.grant_mode, grant_version = EXCLUDED.grant_version;

-- ---------------------------------------------------------------------
-- Narrative store.
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.report_narrative (
    narrative_id      BIGSERIAL PRIMARY KEY,
    company_id        INTEGER      NOT NULL,
    report_key        VARCHAR(120) NOT NULL,
    definition_version INTEGER     NOT NULL DEFAULT 1,

    -- The question this narrative answers. Same components as the snapshot
    -- key, so a narrative can always be traced back to the exact result set.
    date_from         DATE,
    date_to           DATE,
    scope_hash        CHAR(64)     NOT NULL,
    filter_hash       CHAR(64)     NOT NULL,
    locale            VARCHAR(8)   NOT NULL DEFAULT 'en',

    -- What the model was given, and what it said.
    facts_json        JSONB        NOT NULL,
    headline          TEXT         NOT NULL,
    body              TEXT         NOT NULL,
    bullets_json      JSONB        NOT NULL DEFAULT '[]'::jsonb,
    risk_level        VARCHAR(16)  NOT NULL DEFAULT 'watch',

    -- Provenance. 'rule' is a first-class outcome, not a failure: a narrative
    -- that reads slightly flatter but is arithmetically incapable of being
    -- wrong is the right answer whenever the model is unavailable.
    generator         VARCHAR(16)  NOT NULL,
    guard_status      VARCHAR(24)  NOT NULL DEFAULT 'passed',
    model_name        VARCHAR(120),
    provider_name     VARCHAR(40),
    prompt_tokens     INTEGER      NOT NULL DEFAULT 0,
    completion_tokens INTEGER      NOT NULL DEFAULT 0,
    duration_ms       INTEGER      NOT NULL DEFAULT 0,

    generated_by      VARCHAR(180),
    generated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),

    CONSTRAINT report_narrative_generator_chk
        CHECK (generator IN ('ai', 'rule')),
    CONSTRAINT report_narrative_guard_chk
        CHECK (guard_status IN ('passed', 'not_applicable', 'rejected_unknown_number',
                                'rejected_empty', 'rejected_too_long')),
    CONSTRAINT report_narrative_risk_chk
        CHECK (risk_level IN ('healthy', 'watch', 'warning', 'critical')),
    -- A rule-generated narrative can never have failed the guard, because it
    -- only ever prints numbers it was handed. Catching that inconsistency here
    -- means a bug in the service cannot quietly write a nonsensical row.
    CONSTRAINT report_narrative_rule_guard_chk
        CHECK (generator <> 'rule' OR guard_status IN ('passed', 'not_applicable'))
);

-- One current narrative per exact question and language. Re-generating
-- replaces it rather than accumulating history: the interesting artefact is
-- the current explanation of a given result, and unbounded growth here would
-- be pure cost.
CREATE UNIQUE INDEX IF NOT EXISTS report_narrative_question_uk
    ON public.report_narrative (company_id, report_key, definition_version,
                                COALESCE(date_from, DATE '0001-01-01'),
                                COALESCE(date_to,   DATE '0001-01-01'),
                                scope_hash, filter_hash, locale);

CREATE INDEX IF NOT EXISTS report_narrative_company_generated_idx
    ON public.report_narrative (company_id, generated_at DESC);

-- Partial index over the interesting minority. Rejections should be rare; if
-- they stop being rare, that is a prompt regression and somebody needs to see
-- it without scanning the whole table.
CREATE INDEX IF NOT EXISTS report_narrative_guard_failures_idx
    ON public.report_narrative (company_id, generated_at DESC)
    WHERE guard_status <> 'passed';

COMMENT ON TABLE public.report_narrative IS
    'AI and rule-generated explanations of report results. facts_json is the '
    'closed set of figures the generator was permitted to mention; guard_status '
    'records whether the output was verified against it.';
COMMENT ON COLUMN public.report_narrative.facts_json IS
    'Verbatim fact bundle handed to the generator. Kept so a disputed narrative '
    'can be audited against the numbers it was actually given.';
COMMENT ON COLUMN public.report_narrative.guard_status IS
    'rejected_unknown_number means the model produced a figure absent from '
    'facts_json and the output was discarded in favour of the rule-based writer.';

-- ---------------------------------------------------------------------
-- Which reports do NOT get a narrative.
--
-- supports_narrative (V198) defaults to TRUE, so today every report claims to
-- support one — including the row-level registers, where it is worse than
-- useless. Summarising a journal register produces "there were 412 entries
-- totalling 1.2M", which the totals row already says. Offer that and people
-- learn within a week that the button is noise, and then they stop pressing it
-- on the reports where it would genuinely have told them something.
--
-- So the flag is cleared for detail, register, ledger and lookup reports. What
-- keeps it is the aggregated and ranked families — a trend, a mix, a ranking
-- or an ageing profile is a shape, and a shape has a story worth a sentence.
--
-- definition_version is deliberately NOT bumped. It is part of the snapshot and
-- narrative cache keys, and it means "the numbers this report produces have
-- changed". Turning a presentation flag on or off changes no figure, so
-- bumping it would throw away every frozen closed-period snapshot for no
-- reason and force them all to be recomputed.
-- ---------------------------------------------------------------------
UPDATE public.report_definition
SET supports_narrative = FALSE,
    updated_at         = NOW()
WHERE report_key IN (
    -- Row-level registers and detail lists
    'sales.order_register',
    'sales.line_detail',
    'inventory.stock_ledger',
    'inventory.stock_on_hand',
    'inventory.adjustments',
    'serial.unit_register',
    'finance.general_ledger',
    'finance.journal_register',
    'finance.account_ledger',
    'ar.open_items',
    'ar.client_statement',
    'cash.shift_register',
    'cash.shift_detail',
    'cash.movements',
    'cash.unclosed_shifts',
    'client.register',
    -- Operational integrity reports: these are already a list of specific
    -- things that are wrong. Prose on top of an exception list adds a layer
    -- between the reader and the exact row they need to go fix.
    'ops.data_integrity',
    'ops.unmapped_tenders',
    'ops.fact_freshness',
    'ops.reconciliation_history',
    'ops.report_usage'
)
AND supports_narrative IS DISTINCT FROM FALSE;

-- Everything not listed above keeps the default. Named here as documentation
-- of intent rather than as a change, and as the guard that a later batch of
-- report definitions does not silently inherit a narrative it was never
-- reviewed for: this asserts the set is exactly what we expect.
DO $$
DECLARE
    unexpected TEXT;
BEGIN
    SELECT string_agg(report_key, ', ' ORDER BY report_key)
      INTO unexpected
      FROM public.report_definition
     WHERE supports_narrative
       AND report_key NOT IN (
            'sales.summary', 'sales.by_branch', 'sales.by_cashier',
            'sales.by_payment_type', 'sales.by_hour', 'sales.by_product',
            'sales.margin_by_product',
            'inventory.valuation', 'inventory.damages',
            'purchase.summary', 'purchase.by_product', 'purchase.supplier_aging',
            'finance.trial_balance', 'finance.profit_loss', 'finance.balance_sheet',
            'finance.expenses', 'finance.aged_receivable', 'finance.aged_payable',
            'ar.aging_by_client',
            'client.top_clients',
            'ops.anomaly_feed'
       );

    IF unexpected IS NOT NULL THEN
        RAISE WARNING 'Reports carry supports_narrative but were not reviewed for it: %. '
                      'Decide explicitly in a later migration.', unexpected;
    END IF;
END $$;
