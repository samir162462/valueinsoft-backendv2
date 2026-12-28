package com.example.valueinsoftbackend.DatabaseRequests.DbMoney;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

class DBMSupplierReceiptPagingTest {

    @Test
    @SuppressWarnings("unchecked")
    void pageUsesACompositeNewestFirstCursorAndHardRepositoryLimit() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DBMSupplierReceipt repository = new DBMSupplierReceipt(jdbc);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> arguments = ArgumentCaptor.forClass(Object[].class);
        doReturn(List.of()).when(jdbc).query(
                sql.capture(), any(RowMapper.class), arguments.capture());
        Timestamp before = Timestamp.from(Instant.parse("2026-08-19T08:00:00Z"));

        repository.findSupplierReceiptsPage(7, 22, 3, before, 500, 9_999);

        String quote = Character.toString(34);
        assertTrue(sql.getValue().contains(
                "receipt." + quote + "receiptTime" + quote + " < ?"));
        assertTrue(sql.getValue().contains(
                "receipt." + quote + "srId" + quote + " < ?"));
        assertTrue(sql.getValue().contains(
                "ORDER BY receipt." + quote + "receiptTime" + quote + " DESC, receipt."
                        + quote + "srId" + quote + " DESC LIMIT ?"));
        assertArrayEquals(
                new Object[]{7, 22, 3, 3, before, before, 500, 201}, arguments.getValue());
    }
}
