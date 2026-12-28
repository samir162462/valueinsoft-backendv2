-- Live sales must expose the same fields and filter aliases as the daily facts.
-- Count each order once even when several products remain after returns.
UPDATE public.report_definition_source
   SET from_sql = $source$(
           SELECT o.branch_id, o.order_date AS sale_date, o.payment_type,
                  o."salesUser" AS cashier, 1 AS order_count,
                  SUM(d.total::numeric) AS gross_amount,
                  SUM(a.discount) AS discount_amount,
                  SUM(d.total::numeric - a.discount) AS net_amount,
                  SUM(d.total::numeric - a.discount -
                      COALESCE(s.cost, d.quantity * COALESCE(p.buying_price, 0))) AS margin_amount
             FROM {{schema}}.rpt_sales_order o
             JOIN {{schema}}.rpt_sales_order_line d
               ON d.branch_id = o.branch_id AND d."orderId" = o."orderId"
             LEFT JOIN {{schema}}.inventory_product p ON p.product_id = d."productId"
             CROSS JOIN LATERAL (
                 SELECT CASE WHEN o.gross_amount > 0
                             THEN o.discount_amount * (d.total::numeric / o.gross_amount)
                             ELSE 0 END AS discount
             ) a
             LEFT JOIN LATERAL (
                 SELECT SUM(u.acquisition_cost) AS cost
                   FROM {{schema}}.inventory_product_unit u
                  WHERE u.branch_id = d.branch_id AND u.product_id = d."productId"
                    AND u.sale_order_id = d."orderId" AND u.sale_order_detail_id = d."orderDetailsId"
             ) s ON true
            WHERE COALESCE(d."bouncedBack", 0) = 0
            GROUP BY o.branch_id, o."orderId", o.order_date, o.payment_type, o."salesUser"
       ) f$source$,
       date_column = 'f.sale_date', branch_column = 'f.branch_id'
 WHERE report_key = 'sales.summary' AND data_source_mode = 'live';

UPDATE public.report_definition
   SET definition_version = definition_version + 1, updated_at = NOW()
 WHERE report_key = 'sales.summary';
