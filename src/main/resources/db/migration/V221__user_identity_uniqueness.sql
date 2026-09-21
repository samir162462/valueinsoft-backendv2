-- Do not auto-merge/delete existing identities. A conflict stops rollout for review.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM public.users GROUP BY "userName" HAVING COUNT(*) > 1) THEN
        RAISE EXCEPTION 'Duplicate usernames require reviewed remediation before identity uniqueness can be enabled';
    END IF;
    IF EXISTS (SELECT 1 FROM public.users WHERE "userEmail" IS NOT NULL
               GROUP BY "userEmail" HAVING COUNT(*) > 1) THEN
        RAISE EXCEPTION 'Duplicate user emails require reviewed remediation before identity uniqueness can be enabled';
    END IF;
END $$;

-- Match existing exact-value lookup semantics. Anonymous signup and onboarding share these constraints.
CREATE UNIQUE INDEX ux_users_identity_username ON public.users ("userName");
CREATE UNIQUE INDEX ux_users_identity_email ON public.users ("userEmail") WHERE "userEmail" IS NOT NULL;
