-- V220.1: make existing user emails compatible with V221 (unique usernames and emails).
--
-- V221 refuses to run while user emails are duplicated. Decision (22 Sep 2026): email stays
-- a unique account identity, so legacy rows are corrected here, right before V221:
--   1. Blank or whitespace-only emails are missing values and become NULL.
--      V221's unique email index ignores NULL emails.
--   2. When several accounts share an email, one account keeps it: a company owner first,
--      otherwise the oldest account (lowest id). The other accounts get NULL.
--
-- No account is deleted or merged. Usernames, passwords, roles and branches do not change,
-- so sign-in (by username) keeps working for every account.
-- Every cleared value is recorded in public.user_email_remediation_log for review and,
-- if needed, manual restoration.

CREATE TABLE IF NOT EXISTS public.user_email_remediation_log (
    id                    BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id               INTEGER     NOT NULL,
    user_name             TEXT,
    original_email        TEXT        NOT NULL,
    reason                TEXT        NOT NULL CHECK (reason IN ('blank_email', 'shared_email')),
    email_kept_by_user_id INTEGER,
    remediated_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);

COMMENT ON TABLE public.user_email_remediation_log IS
    'User emails cleared by migration V220.1 so that V221 could enforce unique emails. original_email is the previous value.';

-- 1. Blank or whitespace-only emails become NULL.
WITH cleared AS (
    INSERT INTO public.user_email_remediation_log (user_id, user_name, original_email, reason)
    SELECT u.id, u."userName", u."userEmail", 'blank_email'
    FROM public.users u
    WHERE u."userEmail" IS NOT NULL
      AND u."userEmail" !~ '\S'
    RETURNING user_id
)
UPDATE public.users u
SET "userEmail" = NULL
FROM cleared c
WHERE u.id = c.user_id;

-- 2. Shared emails: one account keeps the email (company owner first, then lowest id),
--    the others get NULL.
WITH holders AS (
    SELECT u.id,
           u."userName",
           u."userEmail",
           EXISTS (SELECT 1 FROM public."Company" c WHERE c."ownerId" = u.id) AS owns_company
    FROM public.users u
    WHERE u."userEmail" IS NOT NULL
),
ranked AS (
    SELECT h.id,
           h."userName",
           h."userEmail",
           row_number()      OVER holder_order AS holder_rank,
           first_value(h.id) OVER holder_order AS keeper_id
    FROM holders h
    WINDOW holder_order AS (PARTITION BY h."userEmail" ORDER BY h.owns_company DESC, h.id)
),
cleared AS (
    INSERT INTO public.user_email_remediation_log (user_id, user_name, original_email, reason, email_kept_by_user_id)
    SELECT r.id, r."userName", r."userEmail", 'shared_email', r.keeper_id
    FROM ranked r
    WHERE r.holder_rank > 1
    RETURNING user_id, original_email
)
UPDATE public.users u
SET "userEmail" = NULL
FROM cleared c
WHERE u.id = c.user_id
  AND u."userEmail" = c.original_email;

-- Summary line in the Flyway startup log.
DO $$
DECLARE
    blank_count  BIGINT;
    shared_count BIGINT;
BEGIN
    SELECT count(*) FILTER (WHERE reason = 'blank_email'),
           count(*) FILTER (WHERE reason = 'shared_email')
    INTO blank_count, shared_count
    FROM public.user_email_remediation_log;

    RAISE NOTICE 'V220.1 cleared % blank and % shared user emails (see public.user_email_remediation_log)',
        blank_count, shared_count;
END $$;
