package com.example.valueinsoftbackend.DatabaseRequests.DbPOS;

import com.example.valueinsoftbackend.Model.ProductFilter;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

class DbPosProductPlatformLimitTest {

    @Test
    @SuppressWarnings("unchecked")
    void platformDetailReadOrdersAndLimitsInsideSql() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        DbPosProduct repository = new DbPosProduct(jdbc);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<MapSqlParameterSource> parameters =
                ArgumentCaptor.forClass(MapSqlParameterSource.class);
        doReturn(List.of()).when(jdbc).query(
                sql.capture(), parameters.capture(), any(RowMapper.class));

        repository.getLatestProductsForPlatform("11", 7, filter(), 9_999);

        assertTrue(sql.getValue().contains(
                "ORDER BY prod.buying_day DESC NULLS LAST, prod.product_id DESC"));
        assertTrue(sql.getValue().endsWith("LIMIT :platformLimit"));
        assertEquals(1000, parameters.getValue().getValue("platformLimit"));
    }

    private ProductFilter filter() {
        return new ProductFilter(false, false, false, false, 0, 100000, null, null);
    }
}
