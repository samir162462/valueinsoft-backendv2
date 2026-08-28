-- Read-only readiness audit for car_workshop and mobile_shop tenants.
-- Run after Flyway migration V216. This script does not update tenant data.
-- Review suggested_action before using existing admin/onboarding APIs to remediate a tenant.

WITH scoped_tenants AS (
    SELECT
        t.tenant_id,
        c."companyName" AS company_name,
        c."ownerId" AS owner_user_id,
        t.business_package_id,
        t.template_id,
        t.status AS tenant_status,
        t.config_version AS tenant_config_version,
        bp.onboarding_label AS expected_branch_major,
        bp.default_template_id AS expected_template_id,
        bp.config_version AS package_config_version,
        os.status AS onboarding_status,
        os.current_step AS onboarding_step,
        os.required_next_action,
        to_regclass(format('%I.%I', 'c_' || t.tenant_id, 'CategoryJson')) IS NOT NULL AS category_table_exists,
        EXISTS (
            SELECT 1
            FROM public.tenant_role_assignments tra
            WHERE tra.tenant_id = t.tenant_id
              AND tra.user_id = c."ownerId"
              AND lower(tra.role_id) = 'owner'
              AND tra.status = 'active'
        ) AS owner_role_active,
        EXISTS (
            SELECT 1
            FROM public.users u
            JOIN public."Branch" owner_branch ON owner_branch."branchId" = u."branchId"
            WHERE u.id = c."ownerId"
              AND owner_branch."companyId" = t.tenant_id
        ) AS owner_branch_assigned,
        (
            SELECT count(*)
            FROM public.tenant_module_overrides tmo
            WHERE tmo.tenant_id = t.tenant_id
        ) AS explicit_module_override_count
    FROM public.tenants t
    JOIN public."Company" c ON c.id = t.tenant_id
    JOIN public.business_packages bp ON bp.package_id = t.business_package_id
    LEFT JOIN public.onboarding_states os ON os.tenant_id = t.tenant_id
    WHERE t.business_package_id IN ('car_workshop', 'mobile_shop')
),
branch_readiness AS (
    SELECT
        st.tenant_id,
        count(b."branchId") AS branch_count,
        count(*) FILTER (
            WHERE b."branchId" IS NOT NULL
              AND lower(btrim(coalesce(b."branchMajor", ''))) <> lower(btrim(coalesce(st.expected_branch_major, '')))
        ) AS branch_major_mismatch_count,
        count(*) FILTER (
            WHERE b."branchId" IS NOT NULL
              AND NOT EXISTS (
                  SELECT 1
                  FROM public.branch_subscriptions bs
                  WHERE bs.branch_id = b."branchId"
              )
        ) AS branches_without_billing_count,
        string_agg(
            b."branchId" || ':' || coalesce(b."branchMajor", '<blank>'),
            ', ' ORDER BY b."branchId"
        ) AS branch_majors
    FROM scoped_tenants st
    LEFT JOIN public."Branch" b ON b."companyId" = st.tenant_id
    GROUP BY st.tenant_id
),
package_catalog AS (
    SELECT
        g.package_id,
        count(DISTINCT g.group_id) FILTER (WHERE g.status = 'active') AS active_group_count,
        count(DISTINCT c.category_id) FILTER (WHERE c.status = 'active') AS active_category_count,
        count(DISTINCT s.subcategory_id) FILTER (WHERE s.status = 'active') AS active_subcategory_count
    FROM public.business_package_groups g
    LEFT JOIN public.business_package_categories c ON c.group_id = g.group_id
    LEFT JOIN public.business_package_subcategories s ON s.category_id = c.category_id
    WHERE g.package_id IN ('car_workshop', 'mobile_shop')
    GROUP BY g.package_id
)
SELECT
    st.tenant_id,
    st.company_name,
    st.owner_user_id,
    st.owner_role_active,
    st.owner_branch_assigned,
    st.explicit_module_override_count,
    st.business_package_id,
    st.template_id,
    st.expected_template_id,
    st.tenant_status,
    st.onboarding_status,
    st.onboarding_step,
    st.required_next_action,
    st.tenant_config_version,
    st.package_config_version,
    coalesce(br.branch_count, 0) AS branch_count,
    coalesce(br.branch_major_mismatch_count, 0) AS branch_major_mismatch_count,
    coalesce(br.branches_without_billing_count, 0) AS branches_without_billing_count,
    br.branch_majors,
    st.category_table_exists,
    coalesce(pc.active_group_count, 0) AS active_group_count,
    coalesce(pc.active_category_count, 0) AS active_category_count,
    coalesce(pc.active_subcategory_count, 0) AS active_subcategory_count,
    CASE
        WHEN st.template_id <> st.expected_template_id
            THEN 'Apply/check Flyway V216 template backfill; do not edit tenant tables manually.'
        WHEN coalesce(br.branch_count, 0) = 0
            THEN 'Use the existing first-branch onboarding flow.'
        WHEN NOT st.owner_role_active OR NOT st.owner_branch_assigned
            THEN 'Repair owner role/branch assignment through the existing onboarding or access-admin flow.'
        WHEN coalesce(br.branch_major_mismatch_count, 0) > 0
            THEN 'Review legacy branch labels; new branches are package-enforced. Change legacy labels only after tenant confirmation.'
        WHEN NOT st.category_table_exists
            THEN 'Run the existing tenant schema provisioning repair, then open the category endpoint to seed the package snapshot.'
        WHEN coalesce(pc.active_category_count, 0) = 0
            THEN 'Package catalog is incomplete; verify Flyway V216 before tenant remediation.'
        WHEN coalesce(br.branches_without_billing_count, 0) > 0
            THEN 'Use the existing branch billing recovery/onboarding flow to create the missing pending subscription.'
        WHEN st.tenant_status = 'onboarding' AND st.required_next_action = 'complete_branch_payment'
            THEN 'Expected: collect the first-branch payment; successful payment completes onboarding automatically.'
        ELSE 'Ready; no automatic remediation required.'
    END AS suggested_action
FROM scoped_tenants st
LEFT JOIN branch_readiness br ON br.tenant_id = st.tenant_id
LEFT JOIN package_catalog pc ON pc.package_id = st.business_package_id
ORDER BY st.business_package_id, st.tenant_id;

-- Category JSON is stored in a tenant-specific schema. These generated read-only
-- statements let an operator inspect exact snapshot source/version without a write-capable helper.
SELECT format(
    'SELECT %s AS tenant_id, "BranchId" AS branch_id, "CategoryData"::jsonb #>> ''{source,packageId}'' AS source_package_id, "CategoryData"::jsonb #>> ''{source,packageConfigVersion}'' AS source_config_version, coalesce(("CategoryData"::jsonb ->> ''customized'')::boolean, false) AS customized FROM %I.%I ORDER BY "CategoryJID" DESC;',
    t.tenant_id,
    'c_' || t.tenant_id,
    'CategoryJson'
) AS category_snapshot_audit_query
FROM public.tenants t
WHERE t.business_package_id IN ('car_workshop', 'mobile_shop')
  AND to_regclass(format('%I.%I', 'c_' || t.tenant_id, 'CategoryJson')) IS NOT NULL
ORDER BY t.tenant_id;

-- Global inventory defaults expected by the two packages.
SELECT
    template_key,
    business_line_key,
    display_name,
    is_active
FROM public.inventory_product_template
WHERE template_key IN ('mobile_device', 'mobile_spare_part', 'auto_part', 'auto_consumable', 'auto_accessory')
ORDER BY business_line_key, template_key;
