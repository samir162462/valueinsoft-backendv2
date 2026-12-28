package com.example.valueinsoftbackend.DatabaseRequests.InventoryWorkspace;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import org.springframework.http.HttpStatus;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class DbInventoryWorkspaceCommandGateway {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public DbInventoryWorkspaceCommandGateway(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    // Called inside the serialized transfer transaction, after locking the units.
    public void transferBalance(int companyId, int source, int destination, long productId, int quantity) {
        String table = TenantSqlIdentifiers.inventoryBranchStockBalanceTable(companyId);
        var params = new MapSqlParameterSource("company", companyId).addValue("product", productId)
                .addValue("source", source).addValue("destination", destination).addValue("quantity", quantity);
        jdbcTemplate.queryForList("SELECT branch_id FROM " + table +
                " WHERE product_id=:product AND branch_id IN (:source,:destination) ORDER BY branch_id FOR UPDATE", params);
        int changed = jdbcTemplate.update("UPDATE " + table +
                " SET quantity=quantity-:quantity, version=version+1, updated_at=CURRENT_TIMESTAMP" +
                " WHERE company_id=:company AND branch_id=:source AND product_id=:product" +
                " AND quantity-reserved_qty>=:quantity", params);
        if (changed != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "TRANSFER_STOCK_UNAVAILABLE", "Insufficient unreserved stock");
        }
        jdbcTemplate.update("INSERT INTO " + table +
                " AS balance (company_id,branch_id,product_id,quantity) VALUES (:company,:destination,:product,:quantity)" +
                " ON CONFLICT (branch_id,product_id) DO UPDATE SET quantity=balance.quantity+EXCLUDED.quantity," +
                " version=balance.version+1, updated_at=CURRENT_TIMESTAMP", params);
    }

    public void assignProductToBranch(String actorName, int companyId, int branchId, long productId, Integer defaultSupplierId) {
        String branchProductTable = TenantSqlIdentifiers.inventoryBranchProductTable(companyId);
        String productTable = TenantSqlIdentifiers.inventoryProductTable(companyId);

        // 1. Verify branch belongs to company
        Integer validCompanyId = jdbcTemplate.queryForObject(
                "SELECT \"companyId\" FROM public.\"Branch\" WHERE \"branchId\" = :branchId",
                new MapSqlParameterSource("branchId", branchId),
                Integer.class
        );
        
        if (validCompanyId == null || validCompanyId != companyId) {
            throw new IllegalArgumentException("Branch does not belong to the specified company");
        }

        // 2. Verify product belongs to company tenant schema
        Integer validProductId = jdbcTemplate.queryForObject(
                "SELECT 1 FROM " + productTable + " WHERE product_id = :productId",
                new MapSqlParameterSource("productId", productId),
                Integer.class
        );

        if (validProductId == null) {
            throw new IllegalArgumentException("Product does not belong to the specified company schema");
        }

        // Controllers check capabilities. Verify membership again using the authenticated identity.
        Boolean member = jdbcTemplate.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM public.users u
                    JOIN public."Company" c ON c.id = :companyId
                    LEFT JOIN public."Branch" b ON b."branchId" = u."branchId"
                    WHERE u."userName" = :actorName AND (c."ownerId" = u.id OR b."companyId" = c.id)
                )
                """, new MapSqlParameterSource("actorName", actorName.split(" : ", 2)[0].trim())
                        .addValue("companyId", companyId), Boolean.class);
        if (!Boolean.TRUE.equals(member)) {
            throw new IllegalArgumentException("User does not have permission for this company");
        }

        String sql = """
                INSERT INTO %s (
                    branch_id, product_id, is_active, default_supplier_id, created_at, updated_at
                ) VALUES (
                    :branchId, :productId, TRUE, :supplierId, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
                )
                ON CONFLICT (branch_id, product_id) DO UPDATE
                SET is_active = TRUE,
                    updated_at = CURRENT_TIMESTAMP
                """.formatted(branchProductTable);

        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("branchId", branchId)
                .addValue("productId", productId)
                .addValue("supplierId", defaultSupplierId);

        jdbcTemplate.update(sql, params);
    }
}
