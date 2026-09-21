ALTER TABLE public.users
    ADD COLUMN credential_version BIGINT NOT NULL DEFAULT 0
    CHECK (credential_version >= 0);
-- Deploy this migration before the new application, then replace all old instances.
-- The new verifier rejects all JWTs without credential_version and user_id claims.
