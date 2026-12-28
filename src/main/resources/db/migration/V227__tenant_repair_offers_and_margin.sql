-- Backfill the V38 and V47 objects for tenants created after those migrations.
CREATE FUNCTION public.ensure_tenant_repair_and_offers(target_schema text, target_company_id integer)
RETURNS void LANGUAGE plpgsql AS $$
BEGIN
    IF target_company_id IS NULL OR target_company_id <= 0
       OR target_schema IS DISTINCT FROM format('c_%s', target_company_id)
       OR NOT EXISTS (SELECT 1 FROM public."Company" WHERE id = target_company_id) THEN
        RAISE EXCEPTION 'Invalid tenant scope';
    END IF;
    EXECUTE format('ALTER TABLE IF EXISTS %I."FixArea"
        ADD COLUMN IF NOT EXISTS imei varchar(20),
        ADD COLUMN IF NOT EXISTS "deviceCondition" text,
        ADD COLUMN IF NOT EXISTS accessories text', target_schema);
    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.pos_offers (
            offer_id serial PRIMARY KEY,
            branch_id integer NOT NULL,
            offer_name varchar(100) NOT NULL,
            offer_description text,
            offer_type varchar(20) NOT NULL,
            offer_value numeric(18,2) DEFAULT 0,
            min_order_total numeric(18,2) DEFAULT 0,
            applicable_items jsonb DEFAULT '{}'::jsonb,
            min_quantity integer DEFAULT 1,
            is_active boolean DEFAULT true,
            start_date timestamp,
            end_date timestamp,
            created_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
        )
    $ddl$, target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_pos_offers_branch ON %I.pos_offers (branch_id)', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_pos_offers_active_dates ON %I.pos_offers (is_active, start_date, end_date)', target_schema);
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

ALTER FUNCTION public.complete_new_company_tenant_provisioning(text, integer)
    RENAME TO complete_new_company_tenant_provisioning_before_v227;

CREATE FUNCTION public.complete_new_company_tenant_provisioning(target_schema text, target_company_id integer)
RETURNS boolean LANGUAGE plpgsql AS $$
BEGIN
    IF public.complete_new_company_tenant_provisioning_before_v227(target_schema, target_company_id) IS NOT TRUE THEN
        RAISE EXCEPTION 'Provisioning failed for company %', target_company_id;
    END IF;
    PERFORM public.ensure_tenant_repair_and_offers(target_schema, target_company_id);
    RETURN true;
END $$;

-- The expression already aggregates revenue and margin at the requested grain.
ALTER TABLE public.report_definition_field DROP CONSTRAINT report_definition_field_agg_ck;
ALTER TABLE public.report_definition_field ADD CONSTRAINT report_definition_field_agg_ck
    CHECK (aggregation IS NULL OR aggregation IN ('sum','avg','min','max','count','count_distinct','calculated'));
UPDATE public.report_definition_field SET aggregation = 'calculated'
 WHERE report_key = 'sales.margin_by_product' AND field_key = 'margin_pct'
   AND aggregation = 'max' AND sql_expression ILIKE '%SUM(f.net_amount)%';
