CREATE TABLE public.catalog_category (
    tenant_id integer NOT NULL REFERENCES public.tenants ON DELETE CASCADE,
    category_key varchar(80) NOT NULL,
    parent_key varchar(80),
    name_ar varchar(100),
    name_en varchar(100),
    sort_order bigint NOT NULL,
    PRIMARY KEY (tenant_id, category_key),
    FOREIGN KEY (tenant_id, parent_key) REFERENCES public.catalog_category,
    CHECK (parent_key IS DISTINCT FROM category_key),
    CHECK (coalesce(nullif(btrim(name_ar), ''), nullif(btrim(name_en), '')) IS NOT NULL)
);
CREATE INDEX catalog_category_parent_idx ON public.catalog_category (tenant_id, parent_key, sort_order);
CREATE UNIQUE INDEX catalog_category_sibling_name_idx ON public.catalog_category
    (tenant_id, coalesce(parent_key, ''), lower(coalesce(nullif(btrim(name_en), ''), btrim(name_ar))));

CREATE TABLE public.catalog_activity_profile (
    tenant_id integer PRIMARY KEY REFERENCES public.tenants ON DELETE CASCADE
);
CREATE TABLE public.catalog_company_activity (
    tenant_id integer REFERENCES public.catalog_activity_profile ON DELETE CASCADE,
    activity_key varchar(40) REFERENCES public.inventory_business_line,
    PRIMARY KEY (tenant_id, activity_key)
);
CREATE TABLE public.catalog_branch_activity (
    tenant_id integer NOT NULL,
    branch_id integer NOT NULL REFERENCES public."Branch" ("branchId") ON DELETE CASCADE,
    activity_key varchar(40) NOT NULL,
    PRIMARY KEY (tenant_id, branch_id, activity_key),
    FOREIGN KEY (tenant_id, activity_key) REFERENCES public.catalog_company_activity ON DELETE CASCADE
);
