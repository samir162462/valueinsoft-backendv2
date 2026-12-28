-- Preserve display spelling and existing login behavior. Enforce the same comparison
-- as the registration availability check, including concurrent registrations.
CREATE UNIQUE INDEX ux_users_registration_name ON public.users (lower(btrim("userName")));
CREATE UNIQUE INDEX ux_users_registration_email ON public.users (lower(btrim("userEmail")))
    WHERE "userEmail" IS NOT NULL;
