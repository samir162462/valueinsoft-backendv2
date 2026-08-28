package com.example.valueinsoftbackend.DatabaseRequests.DbPOS;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

class DbPosOrderLegacyShiftLimitTest {

    @Test
    @SuppressWarnings("unchecked")
    void compatibilityDetailQueryHasAnAbsoluteTwoHundredOrderLimit() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DbPosOrder repository = new DbPosOrder(jdbc,
                mock(DbInventoryProductTrackingRepository.class),
                mock(DbInventoryProductUnitRepository.class),
                mock(DbInventoryStockMovementRepository.class));
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> arguments = ArgumentCaptor.forClass(Object[].class);
        doReturn(List.of()).when(jdbc).query(
                sql.capture(), any(RowMapper.class), arguments.capture());

        repository.getOrdersByShiftIdLimited(7, 11, 900, 10_000);

        assertTrue(sql.getValue().endsWith(
                "WHERE ord.shift_id = ? ORDER BY ord.\"orderId\" DESC LIMIT ?"));
        assertArrayEquals(new Object[]{900, 200}, arguments.getValue());
    }
}
