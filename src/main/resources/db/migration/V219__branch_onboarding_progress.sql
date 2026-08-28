-- Resumable, branch-scoped progress for the guided setup journey. Readiness for
-- system-managed steps is derived from operational data; this table stores only
-- explicit user decisions such as "skip for now" and the final launch action.
CREATE TABLE IF NOT EXISTS public.branch_onboarding_progress (
    company_id INTEGER NOT NULL,
    branch_id INTEGER NOT NULL,
    step_key VARCHAR(40) NOT NULL,
    status VARCHAR(20) NOT NULL,
    updated_by VARCHAR(255) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMPTZ,
    CONSTRAINT pk_branch_onboarding_progress PRIMARY KEY (company_id, branch_id, step_key),
    CONSTRAINT fk_branch_onboarding_progress_company
        FOREIGN KEY (company_id) REFERENCES public."Company" (id) ON DELETE CASCADE,
    CONSTRAINT fk_branch_onboarding_progress_branch
        FOREIGN KEY (branch_id) REFERENCES public."Branch" ("branchId") ON DELETE CASCADE,
    CONSTRAINT chk_branch_onboarding_progress_step
        CHECK (step_key IN ('suppliers', 'inventory', 'team', 'launch')),
    CONSTRAINT chk_branch_onboarding_progress_status
        CHECK (status IN ('pending', 'skipped', 'completed'))
);

CREATE INDEX IF NOT EXISTS idx_branch_onboarding_progress_branch
    ON public.branch_onboarding_progress (branch_id, updated_at DESC);

COMMENT ON TABLE public.branch_onboarding_progress IS
    'Persists explicit decisions in the guided branch setup flow; system readiness remains derived from source data.';
