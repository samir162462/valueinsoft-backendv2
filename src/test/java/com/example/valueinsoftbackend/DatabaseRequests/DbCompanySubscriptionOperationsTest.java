package com.example.valueinsoftbackend.DatabaseRequests;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DbCompanySubscriptionOperationsTest {

    private NamedParameterJdbcTemplate jdbc;
    private DbCompanySubscriptionOperations repository;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        jdbc = mock(NamedParameterJdbcTemplate.class);
        repository = new DbCompanySubscriptionOperations(jdbc);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Long.class))).thenReturn(0L);
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class))).thenReturn(List.of());
    }

    @Test
    void ledgerQueryTypesEveryOptionalNullParameter() {
        repository.findLedger(42, "EGP", from(), to(), null, null, null, null, 1, 20);

        String sql = capturedCountSql();
        assertTrue(sql.contains("CAST(:direction AS TEXT) IS NULL"));
        assertTrue(sql.contains("CAST(:transactionType AS TEXT) IS NULL"));
        assertTrue(sql.contains("CAST(:branchId AS INTEGER) IS NULL"));
        assertTrue(sql.contains("CAST(:search AS TEXT) IS NULL"));
        assertFalse(sql.contains(":direction IS NULL"));
    }

    @Test
    void paymentQueryTypesEveryOptionalNullParameter() {
        repository.findPayments(42, "EGP", from(), to(), null, null, null, null, 1, 20);

        String sql = capturedCountSql();
        assertTrue(sql.contains("CAST(:status AS TEXT) IS NULL"));
        assertTrue(sql.contains("CAST(:kind AS TEXT) IS NULL"));
        assertTrue(sql.contains("CAST(:branchId AS INTEGER) IS NULL"));
        assertTrue(sql.contains("CAST(:search AS TEXT) IS NULL"));
        assertFalse(sql.contains(":status IS NULL"));
    }

    @Test
    void branchUsageQueryTypesEveryOptionalNullParameter() {
        repository.findBranchUsage(42, "EGP", null, null, 1, 20);

        String sql = capturedCountSql();
        assertTrue(sql.contains("CAST(:status AS TEXT) IS NULL"));
        assertTrue(sql.contains("CAST(:search AS TEXT) IS NULL"));
        assertFalse(sql.contains(":status IS NULL"));
    }

    private String capturedCountSql() {
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(sql.capture(), any(SqlParameterSource.class), eq(Long.class));
        return sql.getValue();
    }

    private Timestamp from() {
        return Timestamp.from(Instant.parse("2026-08-01T00:00:00Z"));
    }

    private Timestamp to() {
        return Timestamp.from(Instant.parse("2026-08-10T00:00:00Z"));
    }
}
