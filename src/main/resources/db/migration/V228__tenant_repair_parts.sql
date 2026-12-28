-- V39 only updated tenants present at migration time. Reuse the tenant guard from V227.
ALTER FUNCTION public.ensure_tenant_repair_and_offers(text, integer)
    RENAME TO ensure_tenant_repair_and_offers_v227;

CREATE FUNCTION public.ensure_tenant_repair_and_offers(target_schema text, target_company_id integer)
RETURNS void LANGUAGE plpgsql AS $$
BEGIN
    PERFORM public.ensure_tenant_repair_and_offers_v227(target_schema, target_company_id);
    IF to_regclass(format('%I."FixArea"', target_schema)) IS NULL THEN RETURN; END IF;
    EXECUTE format('
        ALTER TABLE %I."FixArea"
            ADD COLUMN IF NOT EXISTS order_id INTEGER
    ', target_schema);

    -- Create table for parts consumed or attached to a repair ticket before checkout
    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.fix_area_parts (
            id SERIAL PRIMARY KEY,
            fa_id INTEGER NOT NULL REFERENCES %I."FixArea"("faId") ON DELETE CASCADE,
            product_id INTEGER NOT NULL,
            quantity INTEGER NOT NULL,
            unit_price INTEGER NOT NULL,
            total INTEGER NOT NULL,
            is_deducted BOOLEAN DEFAULT FALSE
        )
    ', target_schema, target_schema);

    EXECUTE format('
        CREATE INDEX IF NOT EXISTS idx_fix_area_parts_fa_id ON %I.fix_area_parts(fa_id);
    ', target_schema);

    PERFORM public.rpt_passthrough_view(target_schema, target_company_id, 'fix_area_parts', 'rpt_repair_part');
END $$;

DO $$
DECLARE tenant record;
BEGIN
    FOR tenant IN SELECT c.id, n.nspname FROM public."Company" c
        JOIN pg_namespace n ON n.nspname = 'c_' || c.id::text WHERE c.id > 0
    LOOP
        PERFORM public.ensure_tenant_repair_and_offers(tenant.nspname::text, tenant.id);
    END LOOP;
END $$;
