package com.example.valueinsoftbackend.pos.offline.service;

import com.example.valueinsoftbackend.pos.offline.config.OfflinePosProperties;
import com.example.valueinsoftbackend.pos.offline.dto.request.OfflineOrderItemRequest;
import com.example.valueinsoftbackend.pos.offline.dto.request.OfflineOrderRequest;
import com.example.valueinsoftbackend.pos.offline.dto.request.OfflineSyncUploadRequest;
import com.example.valueinsoftbackend.pos.offline.enums.PosClientType;
import com.example.valueinsoftbackend.pos.offline.exception.OfflineSyncException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Batch-level admission control on the offline sync upload endpoint.
 *
 * <p>This class is much smaller than its name suggests, and the tests are written to make that
 * explicit rather than to imply coverage the class does not have. Two things are worth knowing
 * before reading them, both established by tracing the call graph rather than by reading the
 * comments in the class:
 *
 * <ul>
 *   <li><b>Only {@code validateBatch} is on the live path.</b> {@code PosOfflineSyncService}
 *       calls it at ingress; {@code validateOrder} is not called from anywhere in {@code src}.
 *       It is tested here anyway, because dead code that looks live is worth pinning — if it is
 *       ever wired up, these tests say what it was written to do.</li>
 *   <li><b>The TODO list in this class is stale.</b> Product resolution, price floors, line and
 *       header total arithmetic, and payment consistency are all implemented — in
 *       {@code OfflineOrderImportValidationService}, which runs asynchronously against the stored
 *       import record and has its own test. Read literally, the TODOs suggest the offline path
 *       accepts unpriced, unbalanced orders. It does not.</li>
 * </ul>
 *
 * <p>The one TODO with nothing behind it anywhere is stock availability, and that is very likely
 * correct rather than missing: an offline sale already happened in the shop, so refusing the sync
 * because stock now reads zero would discard a real transaction. Driving stock negative is the
 * right outcome for a sale that is a historical fact by the time it arrives.
 */
class OfflineOrderValidationServiceTest {

    private OfflinePosProperties props;
    private OfflineOrderValidationService service;

    @BeforeEach
    void setUp() {
        // A real properties object rather than a mock: it is a plain configuration holder, and a
        // bare mock would report both limits as 0 and reject every batch and order.
        props = new OfflinePosProperties();
        service = new OfflineOrderValidationService(props);
    }

    // ---------------------------------------------------------------------
    // validateBatch — the only method actually on the sync path
    // ---------------------------------------------------------------------

    @Test
    void anEmptyBatchIsRejected() {
        OfflineSyncException exception = assertThrows(OfflineSyncException.class, () ->
                service.validateBatch(batchOf(0)));

        assertEquals("VALIDATION_FAILED", exception.getErrorCode());
    }

    @Test
    void aBatchWithANullOrderListIsRejectedRatherThanThrowingNullPointer() {
        OfflineSyncException exception = assertThrows(OfflineSyncException.class, () ->
                service.validateBatch(batch(null)));

        assertEquals("VALIDATION_FAILED", exception.getErrorCode());
    }

    @Test
    void aBatchAtExactlyTheConfiguredLimitIsAccepted() {
        // The check is `size() > max`, so the limit itself is inclusive. A device that fills its
        // outbox to exactly the advertised maximum must not have the whole batch bounced.
        assertDoesNotThrow(() -> service.validateBatch(batchOf(props.getMaxOrdersPerBatch())));
    }

    @Test
    void aBatchOneOverTheConfiguredLimitIsRejectedAsTooLarge() {
        OfflineSyncException exception = assertThrows(OfflineSyncException.class, () ->
                service.validateBatch(batchOf(props.getMaxOrdersPerBatch() + 1)));

        // A distinct code from the empty-batch case: the client can retry a too-large batch by
        // splitting it, which is a different remedy from a malformed one.
        assertEquals("BATCH_TOO_LARGE", exception.getErrorCode());
        assertTrue(exception.getMessage().contains(String.valueOf(props.getMaxOrdersPerBatch())),
                "the message should tell the client what the limit actually is");
    }

    @Test
    void theBatchLimitIsReadFromConfigurationRatherThanHardcoded() {
        // Pinned because the limit is the one lever an operator has if devices start timing out
        // on large uploads; a hardcoded constant would make that lever silently inert.
        props.setMaxOrdersPerBatch(2);

        assertDoesNotThrow(() -> service.validateBatch(batchOf(2)));
        assertEquals("BATCH_TOO_LARGE", assertThrows(OfflineSyncException.class, () ->
                service.validateBatch(batchOf(3))).getErrorCode());
    }

    @Test
    void theDefaultBatchLimitIsFifty() {
        assertEquals(50, props.getMaxOrdersPerBatch());
    }

    // ---------------------------------------------------------------------
    // validateOrder — currently unreferenced; pinned against future wiring
    // ---------------------------------------------------------------------

    @Test
    void anOrderWithoutAnOfflineOrderNumberIsRejected() {
        assertEquals("VALIDATION_FAILED", assertThrows(OfflineSyncException.class, () ->
                service.validateOrder(order(null, "idem-1", 1))).getErrorCode());
        assertEquals("VALIDATION_FAILED", assertThrows(OfflineSyncException.class, () ->
                service.validateOrder(order("   ", "idem-1", 1))).getErrorCode());
    }

    @Test
    void anOrderWithoutAnIdempotencyKeyIsRejected() {
        // The key is what makes a re-sent batch safe. An order arriving without one cannot be
        // deduplicated, so accepting it would mean a retry creates a second sale.
        assertEquals("VALIDATION_FAILED", assertThrows(OfflineSyncException.class, () ->
                service.validateOrder(order("OFF-1", null, 1))).getErrorCode());
        assertEquals("VALIDATION_FAILED", assertThrows(OfflineSyncException.class, () ->
                service.validateOrder(order("OFF-1", "  ", 1))).getErrorCode());
    }

    @Test
    void anOrderWithNoLinesIsRejected() {
        assertEquals("VALIDATION_FAILED", assertThrows(OfflineSyncException.class, () ->
                service.validateOrder(order("OFF-1", "idem-1", 0))).getErrorCode());
        assertEquals("VALIDATION_FAILED", assertThrows(OfflineSyncException.class, () ->
                service.validateOrder(orderWithItems("OFF-1", "idem-1", null))).getErrorCode());
    }

    @Test
    void anOrderAtExactlyTheItemLimitIsAccepted() {
        assertDoesNotThrow(() ->
                service.validateOrder(order("OFF-1", "idem-1", props.getMaxItemsPerOrder())));
    }

    @Test
    void anOrderOneOverTheItemLimitIsRejected() {
        OfflineSyncException exception = assertThrows(OfflineSyncException.class, () ->
                service.validateOrder(order("OFF-1", "idem-1", props.getMaxItemsPerOrder() + 1)));

        // Note this reuses VALIDATION_FAILED rather than getting its own code the way the
        // batch-size check does, so a client cannot distinguish "too many lines" from "no
        // idempotency key" without reading the message.
        assertEquals("VALIDATION_FAILED", exception.getErrorCode());
    }

    @Test
    void theItemLimitIsReadFromConfiguration() {
        props.setMaxItemsPerOrder(3);

        assertDoesNotThrow(() -> service.validateOrder(order("OFF-1", "idem-1", 3)));
        assertEquals("VALIDATION_FAILED", assertThrows(OfflineSyncException.class, () ->
                service.validateOrder(order("OFF-1", "idem-1", 4))).getErrorCode());
    }

    @Test
    void aWellFormedOrderPassesWithoutTouchingPricesOrTotals() {
        // Deliberate: this method inspects structure only. An order whose totals are nonsense
        // still passes here and is caught later by OfflineOrderImportValidationService, which is
        // where the arithmetic actually lives.
        OfflineOrderRequest nonsenseTotals = new OfflineOrderRequest(
                "OFF-1", "local-1", "idem-1", Instant.now(), Instant.now(), "DEV-1",
                9L, null, null, "cash", "EGP",
                new BigDecimal("-999999"), null, null, new BigDecimal("-999999"),
                "PAID", "shift-1", null,
                Collections.nCopies(1, (OfflineOrderItemRequest) null), List.of());

        assertDoesNotThrow(() -> service.validateOrder(nonsenseTotals));
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private OfflineSyncUploadRequest batchOf(int orderCount) {
        return batch(Collections.nCopies(orderCount, order("OFF-1", "idem-1", 1)));
    }

    private OfflineSyncUploadRequest batch(List<OfflineOrderRequest> orders) {
        return new OfflineSyncUploadRequest(
                7L,
                3L,
                11L,
                9L,
                PosClientType.REACT_NATIVE_ANDROID,
                "android",
                "1.4.0",
                "batch-0001",
                Instant.parse("2026-09-12T06:00:00Z"),
                Instant.parse("2026-09-12T08:00:00Z"),
                orders);
    }

    private OfflineOrderRequest order(String offlineOrderNo, String idempotencyKey, int itemCount) {
        return orderWithItems(offlineOrderNo, idempotencyKey,
                Collections.nCopies(itemCount, (OfflineOrderItemRequest) null));
    }

    /**
     * Item contents are irrelevant to this service — it only ever reads {@code items().size()} —
     * so the list is filled with nulls rather than dragging in the whole item DTO.
     */
    private OfflineOrderRequest orderWithItems(String offlineOrderNo,
                                               String idempotencyKey,
                                               List<OfflineOrderItemRequest> items) {
        return new OfflineOrderRequest(
                offlineOrderNo,
                "local-1",
                idempotencyKey,
                Instant.parse("2026-09-12T06:30:00Z"),
                Instant.parse("2026-09-12T06:30:00Z"),
                "DEV-1",
                9L,
                null,
                null,
                "cash",
                "EGP",
                new BigDecimal("100.00"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                new BigDecimal("100.00"),
                "PAID",
                "shift-1",
                null,
                items,
                List.of());
    }
}
