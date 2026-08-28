package com.example.valueinsoftbackend.DatabaseRequests.DbPOS;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.math.BigDecimal;
import java.sql.ResultSet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DbPosOrderShiftSummaryTest {

    @Test
    @SuppressWarnings("unchecked")
    void summaryAggregatesOneShiftWithoutJoiningOrMaterializingDetails() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DbPosOrder repository = new DbPosOrder(jdbc,
                mock(DbInventoryProductTrackingRepository.class),
                mock(DbInventoryProductUnitRepository.class),
                mock(DbInventoryStockMovementRepository.class));
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> arguments = ArgumentCaptor.forClass(Object[].class);
        when(jdbc.queryForObject(sql.capture(), any(RowMapper.class), arguments.capture()))
                .thenReturn(new ShiftOrderAggregate(0, BigDecimal.ZERO, BigDecimal.ZERO,
                        BigDecimal.ZERO, BigDecimal.ZERO));

        repository.summarizeShiftOrders(7, 11, 900);

        assertTrue(sql.getValue().contains("FROM c_7.\"PosOrder_11\" WHERE shift_id = ?"));
        assertTrue(sql.getValue().contains("COUNT(*) AS order_count"));
        assertTrue(sql.getValue().contains(
                "SUM(COALESCE(\"orderTotal\", 0) + COALESCE(\"orderDiscount\", 0))"));
        assertTrue(sql.getValue().contains("SUM(COALESCE(\"orderDiscount\", 0))"));
        assertTrue(sql.getValue().contains("SUM(COALESCE(\"orderBouncedBack\", 0))"));
        assertTrue(!sql.getValue().contains("PosOrderDetail"));
        assertArrayEquals(new Object[]{900}, arguments.getValue());
    }

    @Test
    @SuppressWarnings("unchecked")
    void summaryMapsTheExactLegacyCloseArithmetic() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DbPosOrder repository = new DbPosOrder(jdbc,
                mock(DbInventoryProductTrackingRepository.class),
                mock(DbInventoryProductUnitRepository.class),
                mock(DbInventoryStockMovementRepository.class));
        ArgumentCaptor<RowMapper<ShiftOrderAggregate>> mapper = ArgumentCaptor.forClass(RowMapper.class);
        when(jdbc.queryForObject(any(String.class), mapper.capture(), any(Object[].class)))
                .thenReturn(null);

        repository.summarizeShiftOrders(7, 11, 900);

        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getInt("order_count")).thenReturn(2);
        when(resultSet.getBigDecimal("gross_sales")).thenReturn(BigDecimal.valueOf(330));
        when(resultSet.getBigDecimal("discount_total")).thenReturn(BigDecimal.valueOf(30));
        when(resultSet.getBigDecimal("refund_total")).thenReturn(BigDecimal.valueOf(5));

        assertEquals(new ShiftOrderAggregate(
                        2, BigDecimal.valueOf(330), BigDecimal.valueOf(295),
                        BigDecimal.valueOf(30), BigDecimal.valueOf(5)),
                mapper.getValue().mapRow(resultSet, 0));
    }
}
