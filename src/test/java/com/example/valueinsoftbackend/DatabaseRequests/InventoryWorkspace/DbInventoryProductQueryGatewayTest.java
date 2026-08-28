package com.example.valueinsoftbackend.DatabaseRequests.InventoryWorkspace;

import com.example.valueinsoftbackend.Model.InventoryWorkspace.InventoryCatalogFilters;
import com.example.valueinsoftbackend.Model.InventoryWorkspace.InventoryCatalogItem;
import com.example.valueinsoftbackend.Model.InventoryWorkspace.InventorySort;
import com.example.valueinsoftbackend.Model.Request.InventoryWorkspace.InventoryCatalogBrowseRequest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DbInventoryProductQueryGatewayTest {

    @Test
    void buildsServerProjectedSearchAndUnionStockFiltersForTheProductGrid() {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        when(jdbcTemplate.query(
                anyString(),
                any(MapSqlParameterSource.class),
                org.mockito.ArgumentMatchers.<RowMapper<InventoryCatalogItem>>any()
        )).thenReturn(List.of());
        when(jdbcTemplate.queryForObject(
                anyString(),
                any(MapSqlParameterSource.class),
                eq(Long.class)
        )).thenReturn(0L);

        InventoryCatalogFilters filters = new InventoryCatalogFilters();
        filters.setStockState(new ArrayList<>(List.of("IN_STOCK", "OUT_OF_STOCK")));
        filters.setLowStockThreshold(8);
        filters.setQuantityMin(0);

        InventoryCatalogBrowseRequest request = new InventoryCatalogBrowseRequest();
        request.setCompanyId(1074);
        request.setBranchId(1095);
        request.setQuery("هاتف");
        request.setPage(1);
        request.setPageSize(25);
        request.setFilters(filters);
        request.setSort(new InventorySort("stockStatus", "asc"));

        new DbInventoryProductQueryGateway(jdbcTemplate).browseCatalog("inventory-user", request);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<MapSqlParameterSource> parameterCaptor = ArgumentCaptor.forClass(MapSqlParameterSource.class);
        verify(jdbcTemplate).query(
                sqlCaptor.capture(),
                parameterCaptor.capture(),
                org.mockito.ArgumentMatchers.<RowMapper<InventoryCatalogItem>>any()
        );

        String sql = sqlCaptor.getValue();
        MapSqlParameterSource parameters = parameterCaptor.getValue();
        assertTrue(sql.contains("p.sku ILIKE :query"));
        assertTrue(sql.contains("unit_search.imei ILIKE :query"));
        assertTrue(sql.contains("COALESCE(NULLIF(imei, ''), NULLIF(serial_number, ''), unit_identifier)"));
        assertTrue(sql.contains("ARRAY_AGG(COALESCE(unit.supplier_id, 0)::bigint ORDER BY product_unit_id) FILTER (WHERE status = 'AVAILABLE')"));
        assertTrue(sql.contains("ARRAY_AGG(COALESCE(unit_supplier.\"SupplierName\", '') ORDER BY product_unit_id) FILTER (WHERE status = 'AVAILABLE')"));
        assertTrue(sql.contains("AS \"availableQuantity\""));
        assertTrue(sql.contains("AS \"forecastQuantity\""));
        assertTrue(sql.contains("AS \"marginPct\""));
        assertTrue(sql.contains("AS \"lastMovementAt\""));
        assertTrue(sql.contains(" > 0 OR CASE WHEN"));
        assertTrue(sql.contains("ORDER BY CASE WHEN"));
        assertEquals("%هاتف%", parameters.getValue("query"));
        assertEquals(8, parameters.getValue("lowStockThreshold"));
        assertEquals(25, parameters.getValue("limit"));
        assertEquals(0, parameters.getValue("offset"));
    }
}
