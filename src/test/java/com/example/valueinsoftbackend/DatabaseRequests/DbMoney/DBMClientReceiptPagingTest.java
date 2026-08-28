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

class DBMClientReceiptPagingTest {

    @Test
    @SuppressWarnings("unchecked")
    void clientPageUsesCompositeCursorAndRepositoryHardLimit() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DBMClientReceipt repository = new DBMClientReceipt(jdbc);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        doReturn(List.of()).when(jdbc).query(sql.capture(), any(RowMapper.class), args.capture());
        Timestamp before = Timestamp.from(Instant.parse("2026-08-19T08:00:00Z"));

        repository.findClientReceiptsPage(7, 22, before, 500, 9_999);

        String quote = Character.toString(34);
        assertTrue(sql.getValue().contains(quote + "time" + quote + " < ?"));
        assertTrue(sql.getValue().contains(quote + "crId" + quote + " < ?"));
        assertTrue(sql.getValue().contains("ORDER BY " + quote + "time" + quote
                + " DESC, " + quote + "crId" + quote + " DESC LIMIT ?"));
        assertArrayEquals(new Object[]{22, before, before, 500, 201}, args.getValue());
    }

    @Test
    @SuppressWarnings("unchecked")
    void branchPageKeepsRangeBeforeCursorAndLimit() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DBMClientReceipt repository = new DBMClientReceipt(jdbc);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        doReturn(List.of()).when(jdbc).query(sql.capture(), any(RowMapper.class), args.capture());
        Timestamp start = Timestamp.from(Instant.parse("2026-08-01T00:00:00Z"));
        Timestamp end = Timestamp.from(Instant.parse("2026-08-19T23:59:59Z"));
        Timestamp before = Timestamp.from(Instant.parse("2026-08-10T08:00:00Z"));

        repository.findBranchReceiptsPage(7, 11, start, end, before, 500, 9_999);

        assertTrue(sql.getValue().contains("BETWEEN ? AND ?"));
        assertTrue(sql.getValue().contains("LIMIT ?"));
        assertArrayEquals(new Object[]{11, start, end, before, before, 500, 201}, args.getValue());
    }

    @Test
    @SuppressWarnings("unchecked")
    void clientPageCanApplyAuthorizedBranchScopeBeforeCursor() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DBMClientReceipt repository = new DBMClientReceipt(jdbc);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        doReturn(List.of()).when(jdbc).query(sql.capture(), any(RowMapper.class), args.capture());
        Timestamp before = Timestamp.from(Instant.parse("2026-08-19T08:00:00Z"));

        repository.findClientReceiptsPage(7, 22, 11, before, 500, 51);

        assertTrue(sql.getValue().contains("\"clientId\" = ? AND \"branchId\" = ?"));
        assertArrayEquals(new Object[]{22, 11, before, before, 500, 51}, args.getValue());
    }
}
