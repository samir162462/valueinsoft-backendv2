-- Live lines cover new tenants before the first scheduled fact refresh.
-- A bounce returns the whole detail, including when the detail has multiple units.
UPDATE public.report_definition_source
   SET data_source_mode = 'live',
       from_sql = $source$(
           SELECT l.*, l.net_amount - l.cost_amount AS margin_amount
             FROM (
                 SELECT o.branch_id, o.order_date AS sale_date, d."productId" AS product_id,
                        d."itemName" AS product_name, o.payment_type, o."salesUser" AS cashier,
                        d.total::numeric - CASE WHEN o.gross_amount > 0
                            THEN o.discount_amount * (d.total::numeric / o.gross_amount)
                            ELSE 0 END AS net_amount,
                        COALESCE(s.cost, d.quantity * COALESCE(p.buying_price, 0)) AS cost_amount
                   FROM {{schema}}.rpt_sales_order o
                   JOIN {{schema}}.rpt_sales_order_line d
                     ON d.branch_id = o.branch_id AND d."orderId" = o."orderId"
                   LEFT JOIN {{schema}}.inventory_product p ON p.product_id = d."productId"
                   LEFT JOIN LATERAL (
                       SELECT SUM(u.acquisition_cost) AS cost
                         FROM {{schema}}.inventory_product_unit u
                        WHERE u.branch_id = d.branch_id AND u.product_id = d."productId"
                          AND u.sale_order_id = d."orderId" AND u.sale_order_detail_id = d."orderDetailsId"
                   ) s ON true
                  WHERE COALESCE(d."bouncedBack", 0) = 0
             ) l
       ) f$source$
 WHERE report_key = 'sales.margin_by_product' AND data_source_mode = 'fact';

UPDATE public.report_definition
   SET data_source_mode = 'live', definition_version = definition_version + 1,
       cache_ttl_seconds = 0, updated_at = NOW()
 WHERE report_key = 'sales.margin_by_product' AND data_source_mode = 'fact';
