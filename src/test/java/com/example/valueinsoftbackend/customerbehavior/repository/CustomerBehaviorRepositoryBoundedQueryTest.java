package com.example.valueinsoftbackend.customerbehavior.repository;

import com.example.valueinsoftbackend.customerbehavior.dto.CustomerBehaviorConfig;
import com.example.valueinsoftbackend.customerbehavior.dto.CustomerSegment;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.sql.Timestamp;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

class CustomerBehaviorRepositoryBoundedQueryTest {

    @Test
    @SuppressWarnings("unchecked")
    void customerSearchPushesCompleteClassificationFilteringSortingCountAndPagingIntoSql() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        CustomerBehaviorRepository repository = new CustomerBehaviorRepository(
                jdbc, mock(DataSource.class), 500);
        ArgumentCaptor<String> countSql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> pageSql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<MapSqlParameterSource> parameters =
                ArgumentCaptor.forClass(MapSqlParameterSource.class);
        doReturn(3L).when(jdbc).queryForObject(
                countSql.capture(), parameters.capture(), eq(Long.class));
        doReturn(List.of(record())).when(jdbc).query(
                pageSql.capture(), any(MapSqlParameterSource.class), any(RowMapper.class));
        CustomerBehaviorSearchCriteria criteria = new CustomerBehaviorSearchCriteria(
                CustomerSegment.ACTIVE,
                2,
                " 50%_! ",
                2,
                100,
                CustomerBehaviorSearchCriteria.Sort.CUSTOMER_NAME,
                true,
                config());

        CustomerBehaviorMetricPage result = repository.searchCustomerMetrics(scope(), criteria);

        assertEquals(3, result.total());
        assertEquals(2, result.page());
        assertEquals(100, result.pageSize());
        assertEquals(1, result.totalPages());
        assertEquals(1, result.items().size());
        assertTrue(countSql.getValue().contains("SELECT COUNT(*) FROM classified"));
        assertTrue(countSql.getValue().contains("primary_segment = :segment"));
        assertTrue(countSql.getValue().contains(":segment = 'ACTIVE'"));
        assertTrue(countSql.getValue().contains(":segment = 'RETURN_RISK'"));
        assertTrue(countSql.getValue().contains("period_order_count >= :minimumOrders"));
        assertTrue(countSql.getValue().contains("masked_phone_value"));
        assertTrue(pageSql.getValue().contains("ORDER BY LOWER(customer_name_value) ASC, c_id ASC"));
        assertTrue(pageSql.getValue().contains("LIMIT :limit OFFSET :offset"));
        assertEquals("ACTIVE", parameters.getValue().getValue("segment"));
        assertEquals(2, parameters.getValue().getValue("minimumOrders"));
        assertEquals("%50!%!_!!%", parameters.getValue().getValue("searchPattern"));
        assertEquals(100, parameters.getValue().getValue("limit"));
        assertEquals(200L, parameters.getValue().getValue("offset"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void oneCustomerQueryWrapsTheSameMetricsSqlWithIdAndLimit() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        CustomerBehaviorRepository repository = new CustomerBehaviorRepository(
                jdbc, mock(DataSource.class), 500);
        CustomerBehaviorMetricRecord expected = record();
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<MapSqlParameterSource> parameters =
                ArgumentCaptor.forClass(MapSqlParameterSource.class);
        doReturn(List.of(expected)).when(jdbc).query(
                sql.capture(), parameters.capture(), any(RowMapper.class));

        CustomerBehaviorMetricRecord actual = repository.findCustomerMetric(scope(), 42).orElseThrow();

        assertSame(expected, actual);
        assertTrue(sql.getValue().contains("SELECT metrics.* FROM ("));
        assertTrue(sql.getValue().contains("WHERE metrics.c_id = :customerId LIMIT 1"));
        assertEquals(42L, parameters.getValue().getValue("customerId"));
    }

    private CustomerBehaviorQueryScope scope() {
        return new CustomerBehaviorQueryScope(
                7, List.of(11, 12),
                LocalDate.of(2026, 5, 1), LocalDate.of(2026, 8, 19),
                Timestamp.valueOf("2026-05-01 00:00:00"),
                Timestamp.valueOf("2026-08-20 00:00:00"));
    }

    private CustomerBehaviorConfig config() {
        return new CustomerBehaviorConfig(
                null, 30, 60, 90, 180, 3, 5,
                BigDecimal.valueOf(500), BigDecimal.valueOf(0.15),
                BigDecimal.valueOf(0.10), 3, "EGP", "Africa/Cairo");
    }

    private CustomerBehaviorMetricRecord record() {
        return new CustomerBehaviorMetricRecord(
                42, "Customer", "0100", 11, "Branch", null,
                0, 0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, BigDecimal.ZERO, null, null,
                null, null, BigDecimal.ZERO, BigDecimal.ZERO);
    }
}
