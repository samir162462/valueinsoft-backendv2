package com.example.valueinsoftbackend.DatabaseRequests;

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

class DbSupplierHistoryPagingTest {

    @Test
    @SuppressWarnings("unchecked")
    void salesPageAppliesCursorOutsideTheRunningBalanceCte() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DbSupplier repository = new DbSupplier(jdbc);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> arguments = ArgumentCaptor.forClass(Object[].class);
        doReturn(List.of()).when(jdbc).query(
                sql.capture(), any(RowMapper.class), arguments.capture());
        Timestamp before = Timestamp.from(Instant.parse("2026-08-19T08:00:00.123456Z"));

        repository.findSupplierSalesPage(11, 22, 7, before, 500, 9_999);

        String quote = Character.toString(34);
        assertTrue(sql.getValue().contains("WITH supplier_sales AS"));
        assertTrue(sql.getValue().contains("SELECT * FROM supplier_sales"));
        assertTrue(sql.getValue().contains(
                "WHERE (" + quote + "time" + quote + " < ? OR ("
                        + quote + "time" + quote + " = ? AND "
                        + quote + "transId" + quote + " < ?))"));
        assertTrue(sql.getValue().contains(
                "ORDER BY " + quote + "time" + quote + " DESC, "
                        + quote + "transId" + quote + " DESC LIMIT ?"));
        assertArrayEquals(
                new Object[]{11, 22, before, before, 500, 201}, arguments.getValue());
    }

    @Test
    @SuppressWarnings("unchecked")
    void returnsPageUsesTheSameCompositeCursorAndLimit() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DbSupplier repository = new DbSupplier(jdbc);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> arguments = ArgumentCaptor.forClass(Object[].class);
        doReturn(List.of()).when(jdbc).query(
                sql.capture(), any(RowMapper.class), arguments.capture());
        Timestamp before = Timestamp.from(Instant.parse("2026-08-19T08:00:00.123456Z"));

        repository.findSupplierReturnsPage(11, 22, 7, before, 500, 9_999);

        assertTrue(sql.getValue().contains("returned." + Character.toString(34) + "time"));
        assertTrue(sql.getValue().contains("LIMIT ?"));
        assertArrayEquals(
                new Object[]{7, 11, 22, before, before, 500, 201}, arguments.getValue());
    }
}
