package com.example.valueinsoftbackend.DatabaseRequests.DbPOS;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.util.List;
import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DbPosShiftPeriodPagingTest {

    @Test
    @SuppressWarnings("unchecked")
    void pageQueryUsesTenantBranchKeysetAndBoundedLimit() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DbPosShiftPeriod repository = new DbPosShiftPeriod(jdbc);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> arguments = ArgumentCaptor.forClass(Object[].class);
        doReturn(List.of()).when(jdbc).query(
                sql.capture(), any(RowMapper.class), arguments.capture());

        repository.findBranchShiftsPage(7, 11, 500, 9_999);

        String quote = Character.toString(34);
        assertTrue(sql.getValue().contains("c_7." + quote + "PosShiftPeriod" + quote));
        assertTrue(sql.getValue().contains(
                "WHERE " + quote + "branchId" + quote + " = ? AND "
                        + quote + "PosSOID" + quote + " < ? ORDER BY "
                        + quote + "PosSOID" + quote + " DESC LIMIT ?"));
        assertArrayEquals(new Object[]{11, 500, 201}, arguments.getValue());
    }

    @Test
    @SuppressWarnings("unchecked")
    void compatibilityListHasAnAbsoluteTwoHundredRowSqlLimit() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DbPosShiftPeriod repository = new DbPosShiftPeriod(jdbc);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        doReturn(List.of()).when(jdbc).query(
                sql.capture(), any(RowMapper.class), any(Object[].class));

        repository.getBranchShifts(7, 11);

        assertTrue(sql.getValue().endsWith("ORDER BY \"PosSOID\" DESC LIMIT 200"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void oldestCompatibilityListAlsoHasAnAbsoluteTwoHundredRowSqlLimit() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DbPosShiftPeriod repository = new DbPosShiftPeriod(jdbc);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        doReturn(List.of()).when(jdbc).query(
                sql.capture(), any(RowMapper.class), any(Object[].class));

        repository.getBranchShiftsLegacy(7, 11);

        assertTrue(sql.getValue().endsWith("ORDER BY \"PosSOID\" DESC LIMIT 200"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void exactLookupIsBranchScopedAndLimitedToOneRow() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DbPosShiftPeriod repository = new DbPosShiftPeriod(jdbc);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> arguments = ArgumentCaptor.forClass(Object[].class);
        doReturn(List.of()).when(jdbc).query(
                sql.capture(), any(RowMapper.class), arguments.capture());

        repository.findBranchShiftById(7, 11, 900);

        assertTrue(sql.getValue().contains("WHERE \"branchId\" = ? AND \"PosSOID\" = ? LIMIT 1"));
        assertArrayEquals(new Object[]{11, 900}, arguments.getValue());
    }

    @Test
    void summaryUsesDatabaseAggregatesInsteadOfMaterializingShifts() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DbPosShiftPeriod repository = new DbPosShiftPeriod(jdbc);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        when(jdbc.queryForObject(sql.capture(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(new com.example.valueinsoftbackend.Model.Response.ShiftBranchSummaryResponse(
                        10, 1, 9, BigDecimal.TEN));

        repository.summarizeBranchShifts(7, 11);

        assertTrue(sql.getValue().contains("COUNT(*) FILTER (WHERE status = ''OPEN'')"));
        assertTrue(sql.getValue().contains("COALESCE(SUM(net_sales), 0)"));
        assertTrue(sql.getValue().contains("WHERE \"branchId\" = ?"));
    }
}
