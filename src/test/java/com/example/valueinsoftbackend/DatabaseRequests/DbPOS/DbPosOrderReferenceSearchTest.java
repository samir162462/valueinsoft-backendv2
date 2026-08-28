package com.example.valueinsoftbackend.DatabaseRequests.DbPOS;

import com.example.valueinsoftbackend.Model.Order;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

class DbPosOrderReferenceSearchTest {

    @Test
    @SuppressWarnings("unchecked")
    void numericReferenceUsesTwoSingleRowQueriesNotShiftHistoryMaterialization() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        doReturn(List.of(), List.of()).when(jdbc).query(
                any(String.class), any(RowMapper.class), any(Object[].class));
        DbPosOrder repository = repository(jdbc);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> arguments = ArgumentCaptor.forClass(Object[].class);
        doReturn(List.of(), List.of()).when(jdbc).query(
                sql.capture(), any(RowMapper.class), arguments.capture());

        Order result = repository.getOrderByReceiptNumber(7, 11, " 900 ");

        assertNull(result);
        assertEquals(2, sql.getAllValues().size());
        assertTrue(sql.getAllValues().get(0).contains("ord.receipt_number = ? LIMIT 1"));
        assertTrue(sql.getAllValues().get(1).contains("ord.\"orderId\" = ? LIMIT 1"));
        assertEquals("900", arguments.getAllValues().get(0)[0]);
        assertEquals(900, arguments.getAllValues().get(1)[0]);
    }

    private DbPosOrder repository(JdbcTemplate jdbc) {
        return new DbPosOrder(jdbc,
                mock(DbInventoryProductTrackingRepository.class),
                mock(DbInventoryProductUnitRepository.class),
                mock(DbInventoryStockMovementRepository.class));
    }
}
