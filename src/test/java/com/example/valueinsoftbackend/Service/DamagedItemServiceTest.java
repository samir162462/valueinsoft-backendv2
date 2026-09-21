package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosDamagedList;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.DamagedItem;
import com.example.valueinsoftbackend.Model.Request.CreateDamagedItemRequest;
import com.example.valueinsoftbackend.Service.finance.FinanceOperationalPostingService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.Timestamp;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Writing off damaged stock, and getting it into finance exactly once.
 *
 * <p>{@code addDamagedItem} performs four writes — the damaged-item row, a stock decrement, a
 * legacy inventory transaction and a modern ledger entry — and only checks all four afterwards. It
 * is {@code @Transactional}, so a failed check rolls the lot back; what the tests pin is that the
 * finance posting is never enqueued when that happens, because the enqueue is the one side effect
 * a rollback cannot undo.
 *
 * <p>That is also why the enqueue is registered as an {@code afterCommit} synchronization rather
 * than called inline. Both branches are covered here: with no transaction active it runs
 * immediately, and with one active it is deferred — the deferral is what stops a rolled-back
 * write-off reaching the ledger, so it gets its own test driving
 * {@code TransactionSynchronizationManager} directly.
 *
 * <p>One defect surfaced while writing these: settling an already-settled item posts a second
 * settlement. See {@link #settlingAnAlreadySettledItemPostsASecondSettlement}.
 */
class DamagedItemServiceTest {

    private static final int COMPANY_ID = 7;
    private static final int BRANCH_ID = 3;
    private static final int PRODUCT_ID = 31;
    private static final int DAMAGED_ID = 4400;
    private static final long STOCK_LEDGER_ID = 9001L;

    private DbPosDamagedList dbPosDamagedList;
    private FinanceOperationalPostingService financeOperationalPostingService;
    private DamagedItemService service;

    @BeforeEach
    void setUp() {
        dbPosDamagedList = Mockito.mock(DbPosDamagedList.class);
        financeOperationalPostingService = Mockito.mock(FinanceOperationalPostingService.class);
        service = new DamagedItemService(dbPosDamagedList, financeOperationalPostingService);

        when(dbPosDamagedList.getProductQuantity(COMPANY_ID, BRANCH_ID, PRODUCT_ID)).thenReturn(10);
        stubAllFourWritesSucceeding();
    }

    @AfterEach
    void tearDown() {
        // A test that opens synchronization must not leak it into the next one.
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    // ---------------------------------------------------------------------
    // Guards
    // ---------------------------------------------------------------------

    @Test
    void everyMethodRejectsANonPositiveTenantIdentifier() {
        assertThrows(IllegalArgumentException.class, () -> service.getDamagedItems(0, BRANCH_ID));
        assertThrows(IllegalArgumentException.class, () -> service.getDamagedItems(COMPANY_ID, 0));
        assertThrows(IllegalArgumentException.class, () -> service.addDamagedItem(0, BRANCH_ID, request()));
        assertThrows(IllegalArgumentException.class, () -> service.deleteDamagedItem(COMPANY_ID, BRANCH_ID, 0));
        assertThrows(IllegalArgumentException.class, () -> service.settleDamagedItem(COMPANY_ID, BRANCH_ID, 0));
    }

    @Test
    void aBranchInTheBodyThatContradictsThePathIsRefused() {
        // The branch arrives twice and both are trusted by the layers below, so a mismatch has to
        // be rejected rather than silently resolved in favour of one of them.
        CreateDamagedItemRequest request = request();
        request.setBranchId(99);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.addDamagedItem(COMPANY_ID, BRANCH_ID, request));

        assertEquals("BRANCH_ID_MISMATCH", exception.getCode());
        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
        verify(dbPosDamagedList, never()).insertDamagedItem(anyInt(), any());
    }

    @Test
    void anUnknownProductIsRefused() {
        when(dbPosDamagedList.getProductQuantity(COMPANY_ID, BRANCH_ID, PRODUCT_ID)).thenReturn(null);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.addDamagedItem(COMPANY_ID, BRANCH_ID, request()));

        assertEquals("PRODUCT_NOT_FOUND", exception.getCode());
        assertEquals(HttpStatus.NOT_FOUND, exception.getStatus());
    }

    @Test
    void writingOffMoreThanIsInStockIsRefused() {
        when(dbPosDamagedList.getProductQuantity(COMPANY_ID, BRANCH_ID, PRODUCT_ID)).thenReturn(4);
        CreateDamagedItemRequest request = request();
        request.setQuantity(5);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.addDamagedItem(COMPANY_ID, BRANCH_ID, request));

        assertEquals("INSUFFICIENT_PRODUCT_QUANTITY", exception.getCode());
        assertEquals(HttpStatus.CONFLICT, exception.getStatus());
        verify(dbPosDamagedList, never()).decrementProductQuantity(anyInt(), anyInt(), anyInt(), anyInt());
    }

    @Test
    void writingOffExactlyTheStockOnHandIsAllowed() {
        // The comparison is `available < requested`, so clearing the last unit is legitimate.
        when(dbPosDamagedList.getProductQuantity(COMPANY_ID, BRANCH_ID, PRODUCT_ID)).thenReturn(5);
        CreateDamagedItemRequest request = request();
        request.setQuantity(5);

        assertDoesNotThrow(() -> service.addDamagedItem(COMPANY_ID, BRANCH_ID, request));
    }

    @Test
    void anUnparseableTimeIsRefusedBeforeAnythingIsWritten() {
        CreateDamagedItemRequest request = request();
        request.setTime("yesterday afternoon");

        ApiException exception = assertThrows(ApiException.class, () ->
                service.addDamagedItem(COMPANY_ID, BRANCH_ID, request));

        assertEquals("INVALID_TIMESTAMP", exception.getCode());
        verify(dbPosDamagedList, never()).insertDamagedItem(anyInt(), any());
    }

    @Test
    void freeTextFieldsAreTrimmedBeforeBeingStored() {
        CreateDamagedItemRequest request = request();
        request.setProductName("  Screen  ");
        request.setReason("  Dropped in transit  ");
        request.setDamagedBy("  courier  ");
        request.setCashierUser("  amina  ");

        service.addDamagedItem(COMPANY_ID, BRANCH_ID, request);

        ArgumentCaptor<DamagedItem> item = ArgumentCaptor.forClass(DamagedItem.class);
        verify(dbPosDamagedList).insertDamagedItem(eq(COMPANY_ID), item.capture());
        assertEquals("Screen", item.getValue().getProductName());
        assertEquals("Dropped in transit", item.getValue().getReason());
        assertEquals("courier", item.getValue().getDamagedBy());
        assertEquals("amina", item.getValue().getCashierUser());
    }

    // ---------------------------------------------------------------------
    // The four writes and their combined check
    // ---------------------------------------------------------------------

    @Test
    void allFourWritesAreMadeForAValidWriteOff() {
        service.addDamagedItem(COMPANY_ID, BRANCH_ID, request());

        verify(dbPosDamagedList).insertDamagedItem(eq(COMPANY_ID), any());
        verify(dbPosDamagedList).decrementProductQuantity(COMPANY_ID, BRANCH_ID, PRODUCT_ID, 2);
        verify(dbPosDamagedList).insertDamagedInventoryTransaction(eq(COMPANY_ID), eq(BRANCH_ID), any());
        verify(dbPosDamagedList).insertDamagedLedgerEntry(eq(COMPANY_ID), eq(BRANCH_ID), any());
    }

    @Test
    void aFailedDamagedItemInsertFailsTheWholeWriteOff() {
        when(dbPosDamagedList.insertDamagedItem(anyInt(), any()))
                .thenReturn(new DbPosDamagedList.AddDamagedItemResult(0));

        assertEquals("DAMAGED_ITEM_WRITE_FAILED", assertThrows(ApiException.class, () ->
                service.addDamagedItem(COMPANY_ID, BRANCH_ID, request())).getCode());
    }

    @Test
    void aStockDecrementThatMatchedNoRowFailsTheWholeWriteOff() {
        // decrementProductQuantity carries `AND quantity >= ?` in its WHERE, so a concurrent sale
        // that drains the stock between the pre-check and the update returns zero rows. That race
        // is precisely what this check catches, and the rollback is what keeps the damaged-item
        // row from surviving a decrement that never happened.
        when(dbPosDamagedList.decrementProductQuantity(anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(0);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.addDamagedItem(COMPANY_ID, BRANCH_ID, request()));

        assertEquals("DAMAGED_ITEM_WRITE_FAILED", exception.getCode());
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, exception.getStatus());
    }

    @Test
    void aDecrementTouchingMoreThanOneRowAlsoFails() {
        // The check is `!= 1`, not `< 1`. Two rows would mean the stock table has duplicate
        // (branch, product) rows, which is worse than none.
        when(dbPosDamagedList.decrementProductQuantity(anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(2);

        assertEquals("DAMAGED_ITEM_WRITE_FAILED", assertThrows(ApiException.class, () ->
                service.addDamagedItem(COMPANY_ID, BRANCH_ID, request())).getCode());
    }

    @Test
    void aMissingInventoryTransactionOrLedgerEntryFailsTheWriteOff() {
        when(dbPosDamagedList.insertDamagedInventoryTransaction(anyInt(), anyInt(), any())).thenReturn(0);
        assertEquals("DAMAGED_ITEM_WRITE_FAILED", assertThrows(ApiException.class, () ->
                service.addDamagedItem(COMPANY_ID, BRANCH_ID, request())).getCode());

        stubAllFourWritesSucceeding();
        when(dbPosDamagedList.insertDamagedLedgerEntry(anyInt(), anyInt(), any()))
                .thenReturn(new DbPosDamagedList.AddDamagedLedgerResult(0L));
        assertEquals("DAMAGED_ITEM_WRITE_FAILED", assertThrows(ApiException.class, () ->
                service.addDamagedItem(COMPANY_ID, BRANCH_ID, request())).getCode());
    }

    @Test
    void aFailedWriteOffNeverReachesFinance() {
        // The load-bearing assertion. @Transactional rolls the four writes back, but an enqueued
        // finance posting would not roll back with them — so the check has to come first.
        when(dbPosDamagedList.decrementProductQuantity(anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(0);

        assertThrows(ApiException.class, () -> service.addDamagedItem(COMPANY_ID, BRANCH_ID, request()));

        verify(financeOperationalPostingService, never())
                .enqueueDamagedItem(anyInt(), anyInt(), any(), anyInt(), nullable(Long.class));
    }

    // ---------------------------------------------------------------------
    // When finance is told
    // ---------------------------------------------------------------------

    @Test
    void withNoTransactionActiveTheFinancePostingIsEnqueuedImmediately() {
        service.addDamagedItem(COMPANY_ID, BRANCH_ID, request());

        verify(financeOperationalPostingService).enqueueDamagedItem(
                eq(COMPANY_ID), eq(BRANCH_ID), any(), eq(DAMAGED_ID), eq(STOCK_LEDGER_ID));
    }

    @Test
    void withATransactionActiveTheFinancePostingWaitsForTheCommit() {
        // The behaviour that matters in production, where a transaction is always active. Until
        // afterCommit fires, finance must not have been told anything.
        TransactionSynchronizationManager.initSynchronization();

        service.addDamagedItem(COMPANY_ID, BRANCH_ID, request());

        verify(financeOperationalPostingService, never())
                .enqueueDamagedItem(anyInt(), anyInt(), any(), anyInt(), nullable(Long.class));

        List<TransactionSynchronization> registered =
                TransactionSynchronizationManager.getSynchronizations();
        assertEquals(1, registered.size(), "exactly one afterCommit hook should be registered");
        registered.get(0).afterCommit();

        verify(financeOperationalPostingService).enqueueDamagedItem(
                eq(COMPANY_ID), eq(BRANCH_ID), any(), eq(DAMAGED_ID), eq(STOCK_LEDGER_ID));
    }

    @Test
    void theStockLedgerIdIsPassedToFinanceAsTheInventoryMovement() {
        // This is the link that lets the finance journal point back at the stock movement it is
        // accounting for; losing it would leave an unexplained write-off in the ledger.
        service.addDamagedItem(COMPANY_ID, BRANCH_ID, request());

        verify(financeOperationalPostingService).enqueueDamagedItem(
                anyInt(), anyInt(), any(), anyInt(), eq(STOCK_LEDGER_ID));
    }

    @Test
    void aZeroValueWriteOffIsRecordedButNotPostedToFinance() {
        // Nothing to post: no cost, no journal. The item is still recorded so stock stays correct.
        CreateDamagedItemRequest request = request();
        request.setAmountTP(0);

        service.addDamagedItem(COMPANY_ID, BRANCH_ID, request);

        verify(dbPosDamagedList).insertDamagedItem(eq(COMPANY_ID), any());
        verify(financeOperationalPostingService, never())
                .enqueueDamagedItem(anyInt(), anyInt(), any(), anyInt(), nullable(Long.class));
    }

    @Test
    void aFinancePostingFailureLeavesTheWriteOffSavedRatherThanUnwindingIt() {
        // Recorded, not endorsed. The enqueue runs after commit, so throwing would achieve nothing
        // — the stock is already gone and the row already written. Swallowing is therefore the
        // right call at this point in the sequence. The consequence is what deserves attention: a
        // damaged item exists with its stock deducted and no finance posting queued, no retry, and
        // a WARN log as the only trace. Nothing reconciles the two afterwards.
        Mockito.doThrow(new IllegalStateException("posting queue unavailable"))
                .when(financeOperationalPostingService)
                .enqueueDamagedItem(anyInt(), anyInt(), any(), anyInt(), nullable(Long.class));

        assertDoesNotThrow(() -> service.addDamagedItem(COMPANY_ID, BRANCH_ID, request()));

        verify(dbPosDamagedList).insertDamagedItem(eq(COMPANY_ID), any());
    }

    // ---------------------------------------------------------------------
    // Settlement
    // ---------------------------------------------------------------------

    @Test
    void settlingAnItemThatDoesNotExistIsRefused() {
        when(dbPosDamagedList.getDamagedItemById(COMPANY_ID, BRANCH_ID, DAMAGED_ID)).thenReturn(null);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.settleDamagedItem(COMPANY_ID, BRANCH_ID, DAMAGED_ID));

        assertEquals("DAMAGED_ITEM_NOT_FOUND", exception.getCode());
        assertEquals(HttpStatus.NOT_FOUND, exception.getStatus());
        verify(dbPosDamagedList, never()).updateDamagedItemPaymentStatus(anyInt(), anyInt(), anyInt(),
                org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void aSettlementThatChangedNothingIsNotPostedToFinance() {
        when(dbPosDamagedList.getDamagedItemById(COMPANY_ID, BRANCH_ID, DAMAGED_ID))
                .thenReturn(damagedItem(false));
        when(dbPosDamagedList.updateDamagedItemPaymentStatus(COMPANY_ID, BRANCH_ID, DAMAGED_ID, true))
                .thenReturn(false);

        assertFalse(service.settleDamagedItem(COMPANY_ID, BRANCH_ID, DAMAGED_ID));

        verify(financeOperationalPostingService, never())
                .enqueueDamagedItemSettlement(anyInt(), anyInt(), any(), anyInt());
    }

    @Test
    void aSuccessfulSettlementIsPostedToFinance() {
        when(dbPosDamagedList.getDamagedItemById(COMPANY_ID, BRANCH_ID, DAMAGED_ID))
                .thenReturn(damagedItem(false));
        when(dbPosDamagedList.updateDamagedItemPaymentStatus(COMPANY_ID, BRANCH_ID, DAMAGED_ID, true))
                .thenReturn(true);

        assertTrue(service.settleDamagedItem(COMPANY_ID, BRANCH_ID, DAMAGED_ID));

        verify(financeOperationalPostingService)
                .enqueueDamagedItemSettlement(eq(COMPANY_ID), eq(BRANCH_ID), any(), eq(DAMAGED_ID));
    }

    @Test
    void aSettlementAlsoWaitsForTheCommit() {
        TransactionSynchronizationManager.initSynchronization();
        when(dbPosDamagedList.getDamagedItemById(COMPANY_ID, BRANCH_ID, DAMAGED_ID))
                .thenReturn(damagedItem(false));
        when(dbPosDamagedList.updateDamagedItemPaymentStatus(COMPANY_ID, BRANCH_ID, DAMAGED_ID, true))
                .thenReturn(true);

        service.settleDamagedItem(COMPANY_ID, BRANCH_ID, DAMAGED_ID);

        verify(financeOperationalPostingService, never())
                .enqueueDamagedItemSettlement(anyInt(), anyInt(), any(), anyInt());

        TransactionSynchronizationManager.getSynchronizations().get(0).afterCommit();

        verify(financeOperationalPostingService)
                .enqueueDamagedItemSettlement(eq(COMPANY_ID), eq(BRANCH_ID), any(), eq(DAMAGED_ID));
    }

    @Test
    void settlingAnAlreadySettledItemPostsASecondSettlement() {
        // Recorded, not endorsed — a real defect. Nothing stops a repeat settlement:
        //
        //   * the service loads the item and has `paid` in hand, but never looks at it;
        //   * DbPosDamagedList.updateDamagedItemPaymentStatus filters on DId, branchId and
        //     Status = 'POSTED' — there is no `AND "Paid" = false` — so setting Paid=true on an
        //     already-paid row still updates one row and returns true;
        //   * `updated == true` is the only condition guarding the enqueue.
        //
        // So two calls to a settle endpoint produce two settlement postings for the same write-off,
        // each for the full amount. Unlike the earn/redeem paths there is no idempotency key here
        // to catch it downstream. The one-line fix is either an `AND "Paid" = false` in the UPDATE
        // or an early return when `item.isPaid()` — the second also gives the caller a clear answer
        // instead of a misleading `true`.
        when(dbPosDamagedList.getDamagedItemById(COMPANY_ID, BRANCH_ID, DAMAGED_ID))
                .thenReturn(damagedItem(true));
        when(dbPosDamagedList.updateDamagedItemPaymentStatus(COMPANY_ID, BRANCH_ID, DAMAGED_ID, true))
                .thenReturn(true);

        service.settleDamagedItem(COMPANY_ID, BRANCH_ID, DAMAGED_ID);
        service.settleDamagedItem(COMPANY_ID, BRANCH_ID, DAMAGED_ID);

        verify(financeOperationalPostingService, times(2))
                .enqueueDamagedItemSettlement(eq(COMPANY_ID), eq(BRANCH_ID), any(), eq(DAMAGED_ID));
    }

    @Test
    void theItemAsItStoodBeforeSettlementIsWhatReachesFinance() {
        // The posting service needs the amount, and it is read from the row loaded before the
        // update rather than re-fetched afterwards.
        DamagedItem item = damagedItem(false);
        when(dbPosDamagedList.getDamagedItemById(COMPANY_ID, BRANCH_ID, DAMAGED_ID)).thenReturn(item);
        when(dbPosDamagedList.updateDamagedItemPaymentStatus(COMPANY_ID, BRANCH_ID, DAMAGED_ID, true))
                .thenReturn(true);

        service.settleDamagedItem(COMPANY_ID, BRANCH_ID, DAMAGED_ID);

        verify(financeOperationalPostingService)
                .enqueueDamagedItemSettlement(anyInt(), anyInt(), eq(item), anyInt());
    }

    // ---------------------------------------------------------------------
    // Reads and deletes
    // ---------------------------------------------------------------------

    @Test
    void listingAndDeletingDelegateStraightToTheRepository() {
        when(dbPosDamagedList.getDamagedList(COMPANY_ID, BRANCH_ID)).thenReturn(List.of());
        when(dbPosDamagedList.deleteDamagedItem(COMPANY_ID, BRANCH_ID, DAMAGED_ID)).thenReturn(true);

        assertTrue(service.getDamagedItems(COMPANY_ID, BRANCH_ID).isEmpty());
        assertTrue(service.deleteDamagedItem(COMPANY_ID, BRANCH_ID, DAMAGED_ID));
    }

    @Test
    void deletingAWriteOffDoesNotReverseItsFinancePosting() {
        // Recorded, not endorsed. delete removes the damaged-item row and nothing else — no stock
        // is returned, and no reversing finance entry is queued. If the original write-off had
        // already posted, deleting the row leaves the journal entry behind with nothing to explain
        // it. Whether delete should exist at all once an item has posted is worth a look.
        when(dbPosDamagedList.deleteDamagedItem(COMPANY_ID, BRANCH_ID, DAMAGED_ID)).thenReturn(true);

        service.deleteDamagedItem(COMPANY_ID, BRANCH_ID, DAMAGED_ID);

        Mockito.verifyNoInteractions(financeOperationalPostingService);
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private void stubAllFourWritesSucceeding() {
        when(dbPosDamagedList.insertDamagedItem(anyInt(), any()))
                .thenReturn(new DbPosDamagedList.AddDamagedItemResult(DAMAGED_ID));
        when(dbPosDamagedList.decrementProductQuantity(anyInt(), anyInt(), anyInt(), anyInt()))
                .thenReturn(1);
        when(dbPosDamagedList.insertDamagedInventoryTransaction(anyInt(), anyInt(), any()))
                .thenReturn(1);
        when(dbPosDamagedList.insertDamagedLedgerEntry(anyInt(), anyInt(), any()))
                .thenReturn(new DbPosDamagedList.AddDamagedLedgerResult(STOCK_LEDGER_ID));
    }

    private CreateDamagedItemRequest request() {
        CreateDamagedItemRequest request = new CreateDamagedItemRequest();
        request.setDId(0);
        request.setProductId(PRODUCT_ID);
        request.setProductName("Screen");
        request.setTime("2026-09-12T10:15:30Z");
        request.setReason("Dropped in transit");
        request.setDamagedBy("courier");
        request.setCashierUser("amina");
        request.setAmountTP(1500);
        request.setPaid(false);
        request.setBranchId(BRANCH_ID);
        request.setQuantity(2);
        return request;
    }

    private DamagedItem damagedItem(boolean paid) {
        return new DamagedItem(
                DAMAGED_ID,
                PRODUCT_ID,
                "Screen",
                Timestamp.valueOf("2026-09-12 10:15:30"),
                "Dropped in transit",
                "courier",
                "amina",
                1500,
                paid,
                BRANCH_ID,
                2);
    }
}
