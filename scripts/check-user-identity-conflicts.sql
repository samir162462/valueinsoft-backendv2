-- Read-only preflight for V221. No passwords, tokens, or identity changes.
BEGIN READ ONLY;
SELECT CASE WHEN btrim("userEmail") = '' THEN 'blank' ELSE 'shared-email' END AS conflict_type,
       min(id) AS group_id, count(*) AS account_count,
       string_agg(id::text, ', ' ORDER BY id) AS account_ids
FROM public.users
WHERE "userEmail" IS NOT NULL
GROUP BY "userEmail"
HAVING count(*) > 1
ORDER BY min(id);
SELECT u.id, u."userName", u."userEmail", u."userRole", u."branchId",
       (SELECT string_agg(c.id::text, ', ' ORDER BY c.id)
          FROM public."Company" c WHERE c."ownerId" = u.id) AS owned_companies
FROM public.users u
WHERE u."userEmail" IN (SELECT "userEmail" FROM public.users
                       WHERE "userEmail" IS NOT NULL GROUP BY "userEmail" HAVING count(*) > 1)
ORDER BY u."userEmail", u.id;
COMMIT;
