-- The ready-onboarding flow introduced explicit payment and completion states.
-- Keep the original values for backward compatibility while allowing the new lifecycle.
ALTER TABLE public.onboarding_states
    DROP CONSTRAINT IF EXISTS chk_onboarding_states_status;

ALTER TABLE public.onboarding_states
    ADD CONSTRAINT chk_onboarding_states_status
        CHECK (status IN (
            'not_started',
            'in_progress',
            'awaiting_payment',
            'complete',
            'completed',
            'blocked',
            'failed_recovery_required'
        )) NOT VALID;

ALTER TABLE public.onboarding_states
    VALIDATE CONSTRAINT chk_onboarding_states_status;

COMMENT ON CONSTRAINT chk_onboarding_states_status ON public.onboarding_states IS
    'Allowed onboarding lifecycle states, including first-branch payment gating and completed-state compatibility.';
