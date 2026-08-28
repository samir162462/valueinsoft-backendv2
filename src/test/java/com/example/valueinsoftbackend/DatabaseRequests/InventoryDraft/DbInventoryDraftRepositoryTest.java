package com.example.valueinsoftbackend.DatabaseRequests.InventoryDraft;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DbInventoryDraftRepositoryTest {

    @Test
    void approvalHistoryCountIncludesOnlyDecisionAndPostingStatuses() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Long.class))).thenReturn(0L);
        DbInventoryDraftRepository repository = new DbInventoryDraftRepository(jdbc, new ObjectMapper());

        repository.count(1095, 1074, null, null, null, null, true);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(sql.capture(), any(SqlParameterSource.class), eq(Long.class));
        String statement = sql.getValue();
        assertTrue(statement.contains("d.status IN ('APPROVED','IN_PROGRESS','COMPLETED','REJECTED','CANCELLED')"));
        assertFalse(statement.contains("PENDING_APPROVAL"));
        assertFalse(statement.contains("'DRAFT'"));
    }

    @Test
    void identifierReservationInsertMatchesV191Columns() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);
        ObjectMapper mapper = new ObjectMapper();
        DbInventoryDraftRepository repository = new DbInventoryDraftRepository(jdbc, mapper);

        ObjectNode payload = mapper.createObjectNode();
        ObjectNode product = payload.putObject("receiptRequest").putObject("product");
        product.put("productName", "Reserved phone");
        product.put("sku", "SKU-100");
        product.put("barcode", "BAR-100");

        repository.storeNormalizedSnapshot(1095, 77L, 0L, payload, "payload-hash");

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeastOnce()).update(sql.capture(), any(SqlParameterSource.class));
        List<String> statements = sql.getAllValues();
        assertTrue(statements.stream().anyMatch(statement ->
                statement.contains("inventory_product_draft_identifier")
                        && statement.contains("identifier_type,normalized_value)")));
        assertFalse(statements.stream().anyMatch(statement -> statement.contains("display_value")));
    }
}
