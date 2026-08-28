package com.example.valueinsoftbackend.DatabaseRequests;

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

class DbClientBoundedLookupTest {

    @Test
    @SuppressWarnings("unchecked")
    void nameLookupUsesOneAllowedBranchQueryAndHardLimit() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DbClient repository = new DbClient(jdbc);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> arguments = ArgumentCaptor.forClass(Object[].class);
        doReturn(List.of()).when(jdbc).query(
                sql.capture(), arguments.capture(), any(RowMapper.class));

        repository.getClientByPhoneNumberOrName(
                7, null, "alice", null, null, List.of(11, 12), 9_999);

        String quote = Character.toString(34);
        assertTrue(sql.getValue().contains(
                "c." + quote + "branchId" + quote + " IN (?,?)"));
        assertTrue(sql.getValue().contains(
                "ORDER BY c.c_id DESC LIMIT ?"));
        assertArrayEquals(new Object[]{11, 12, "%alice%", 50}, arguments.getValue());
    }

    @Test
    @SuppressWarnings("unchecked")
    void latestLookupAlsoClampsTheRequestedLimit() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DbClient repository = new DbClient(jdbc);
        ArgumentCaptor<Object[]> arguments = ArgumentCaptor.forClass(Object[].class);
        doReturn(List.of()).when(jdbc).query(
                any(String.class), arguments.capture(), any(RowMapper.class));

        repository.getLatestClients(7, 9_999, List.of(11, 12));

        assertArrayEquals(new Object[]{11, 12, 50}, arguments.getValue());
    }

    @Test
    @SuppressWarnings("unchecked")
    void platformLatestLookupUsesItsValidatedOneThousandRowCeiling() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DbClient repository = new DbClient(jdbc);
        ArgumentCaptor<Object[]> arguments = ArgumentCaptor.forClass(Object[].class);
        doReturn(List.of()).when(jdbc).query(
                any(String.class), arguments.capture(), any(RowMapper.class));

        repository.getLatestClientsForPlatform(7, 9_999, 11);

        assertArrayEquals(new Object[]{11, 1000}, arguments.getValue());
    }
}
