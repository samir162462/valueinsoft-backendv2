-- V88 covered only tenants already present. Reuse its column and index definitions.
DO $$
DECLARE tenant record;
BEGIN
    FOR tenant IN SELECT n.nspname FROM public."Company" c
        JOIN pg_namespace n ON n.nspname = 'c_' || c.id::text WHERE c.id > 0
    LOOP
        IF to_regclass(format('%I.pos_offline_order_import', tenant.nspname)) IS NOT NULL THEN
            PERFORM public.add_pos_offline_import_reference_columns(tenant.nspname::text);
        END IF;
    END LOOP;
END $$;

ALTER FUNCTION public.complete_new_company_tenant_provisioning(text, integer)
    RENAME TO complete_new_company_tenant_provisioning_before_v230;

CREATE FUNCTION public.complete_new_company_tenant_provisioning(target_schema text, target_company_id integer)
RETURNS boolean LANGUAGE plpgsql AS $$
BEGIN
    IF public.complete_new_company_tenant_provisioning_before_v230(target_schema, target_company_id) IS NOT TRUE THEN
        RAISE EXCEPTION 'Provisioning failed for company %', target_company_id;
    END IF;
    PERFORM public.add_pos_offline_import_reference_columns(target_schema);
    RETURN true;
END $$;
