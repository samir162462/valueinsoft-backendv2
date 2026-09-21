-- Testcontainers-only fixture: never included in production Flyway locations.
CREATE EXTENSION IF NOT EXISTS pgcrypto;
INSERT INTO public.users (id, "userName", "userPassword", "userEmail", "userRole", "branchId", gender)
VALUES (910011, 'p1ownerA', crypt('phase1-test-password', gen_salt('bf', 4)), 'p1a@example.test', 'Client', 0, 0),
       (910012, 'p1ownerB', crypt('phase1-test-password', gen_salt('bf', 4)), 'p1b@example.test', 'Owner', 0, 0),
       (910013, 'p1forged', crypt('phase1-test-password', gen_salt('bf', 4)), 'p1f@example.test', 'Owner', 0, 0);
INSERT INTO public."Company" (id, "companyName", "ownerId", "planName", "planPrice", currency)
VALUES (910001, 'Phase1 tenant A', 910011, 'Test', 0, 'USD'),
       (910002, 'Phase1 tenant B', 910012, 'Test', 0, 'USD');
INSERT INTO public."Branch" ("branchId", "branchName", "companyId")
VALUES (910021, 'Phase1 branch A', 910001), (910022, 'Phase1 branch B', 910002);
UPDATE public.users SET "branchId" = 910021 WHERE id IN (910011, 910013);
UPDATE public.users SET "branchId" = 910022 WHERE id = 910012;
