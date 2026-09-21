package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbSlotsFixArea;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Request.FixAreaSlotCreateRequest;
import com.example.valueinsoftbackend.Model.Request.FixAreaSlotUpdateRequest;
import com.example.valueinsoftbackend.Model.Slots.FixAreaPart;
import com.example.valueinsoftbackend.Model.Slots.SlotsFixArea;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.sql.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Repair-ticket ("fix area") slots.
 *
 * <p>Eight methods over one repository, and the interesting property is not any one of them but
 * how unevenly they are scoped. Read, create and update all carry a branch; mark-paid, reverse and
 * close carry only a company. That is visible from this class alone and is pinned below in
 * {@link #theThreeLifecycleWritesAreScopedToTheCompanyWithNoBranchAtAll}.
 *
 * <p>Two things were checked in the repository and are <em>not</em> problems, recorded so they are
 * not re-investigated. {@code updateFixAreaSlot} builds a {@code SlotsFixArea} with zeros and nulls
 * for five fields it does not intend to change — but the UPDATE's SET clause never mentions those
 * columns, so nothing is wiped. And the same statement carries {@code AND "branchId" = ?}, so the
 * branch taken from the request body acts as a scope filter rather than a reassignment: a wrong
 * branch matches nothing and surfaces as a 404 rather than moving a ticket between branches.
 */
class FixAreaServiceTest {

    private static final int COMPANY_ID = 7;
    private static final int BRANCH_ID = 3;
    private static final int FA_ID = 4400;
    private static final int ORDER_ID = 9001;

    private DbSlotsFixArea dbSlotsFixArea;
    private FixAreaService service;

    @BeforeEach
    void setUp() {
        dbSlotsFixArea = Mockito.mock(DbSlotsFixArea.class);
        service = new FixAreaService(dbSlotsFixArea);
    }

    // ---------------------------------------------------------------------
    // Tenant guards
    // ---------------------------------------------------------------------

    @Test
    void everyMethodRejectsANonPositiveCompany() {
        assertThrows(IllegalArgumentException.class, () -> service.getFixAreaSlots(0, BRANCH_ID, 9));
        assertThrows(IllegalArgumentException.class, () -> service.createFixAreaSlot(0, BRANCH_ID, createRequest()));
        assertThrows(IllegalArgumentException.class, () -> service.updateFixAreaSlot(0, updateRequest()));
        assertThrows(IllegalArgumentException.class, () -> service.getFixSlotById(0, BRANCH_ID, FA_ID));
        assertThrows(IllegalArgumentException.class, () -> service.searchFixSlots(0, "abc"));
        assertThrows(IllegalArgumentException.class, () -> service.markSlotPaidAndSave(0, FA_ID, ORDER_ID));
        assertThrows(IllegalArgumentException.class, () -> service.reverseRepairPayment(0, ORDER_ID));
        assertThrows(IllegalArgumentException.class, () -> service.closeSlot(0, FA_ID));
    }

    @Test
    void onlyTheBranchScopedReadsAndCreateValidateABranch() {
        // Recorded, not endorsed. getFixAreaSlots, getFixSlotById and createFixAreaSlot all demand
        // a positive branch; update, mark-paid, reverse and close never look at one.
        assertThrows(IllegalArgumentException.class, () -> service.getFixAreaSlots(COMPANY_ID, 0, 9));
        assertThrows(IllegalArgumentException.class, () -> service.getFixSlotById(COMPANY_ID, 0, FA_ID));
        assertThrows(IllegalArgumentException.class, () -> service.createFixAreaSlot(COMPANY_ID, 0, createRequest()));
    }

    @Test
    void aBranchInTheBodyThatContradictsThePathIsRefusedOnCreate() {
        FixAreaSlotCreateRequest request = createRequest();
        request.setBranchId(99);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createFixAreaSlot(COMPANY_ID, BRANCH_ID, request));

        assertEquals("BRANCH_ID_MISMATCH", exception.getCode());
        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
        verify(dbSlotsFixArea, never()).insertFixAreaSlot(anyInt(), any());
    }

    @Test
    void updateHasNoEquivalentCrossCheckBecauseItTakesNoPathBranch() {
        // Recorded, not endorsed. createFixAreaSlot compares the body's branch against the path's;
        // updateFixAreaSlot receives no path branch at all and simply uses whatever the body says.
        // It is not a reassignment vector — the UPDATE matches on that branch, so a wrong value
        // finds no row — but it does mean the branch a caller is acting on comes from the payload
        // rather than the route, and the controller authorizes against that same payload value.
        when(dbSlotsFixArea.updateFixAreaSlot(anyInt(), any())).thenReturn(1);
        FixAreaSlotUpdateRequest request = updateRequest();
        request.setBranchId(99);

        service.updateFixAreaSlot(COMPANY_ID, request);

        ArgumentCaptor<SlotsFixArea> slot = ArgumentCaptor.forClass(SlotsFixArea.class);
        verify(dbSlotsFixArea).updateFixAreaSlot(eq(COMPANY_ID), slot.capture());
        assertEquals(99, slot.getValue().getBranchId());
    }

    @Test
    void theThreeLifecycleWritesAreScopedToTheCompanyWithNoBranchAtAll() {
        // Recorded, not endorsed — the sharpest asymmetry in this class. markSlotPaidAndSave,
        // reverseRepairPayment and closeSlot take no branch, validate no branch, and the
        // statements behind them match on faId or order_id alone within the company schema. Every
        // other operation on the same entity is branch-scoped.
        //
        // Whether that is reachable across branches depends on how AuthorizationService resolves a
        // branch-scoped grant when asked with a null branch — the three controller endpoints all
        // pass null. That is worth confirming, because if a branch-scoped `pos.repair.edit` grant
        // satisfies a null-branch check, a user in one branch can settle, reverse or close another
        // branch's repair ticket by supplying its id.
        when(dbSlotsFixArea.markSlotPaidAndSave(anyInt(), anyInt(), anyInt())).thenReturn(1);
        when(dbSlotsFixArea.reverseMarkPaid(anyInt(), anyInt())).thenReturn(1);
        when(dbSlotsFixArea.closeSlot(anyInt(), anyInt())).thenReturn(1);

        service.markSlotPaidAndSave(COMPANY_ID, FA_ID, ORDER_ID);
        service.reverseRepairPayment(COMPANY_ID, ORDER_ID);
        service.closeSlot(COMPANY_ID, FA_ID);

        verify(dbSlotsFixArea).markSlotPaidAndSave(COMPANY_ID, FA_ID, ORDER_ID);
        verify(dbSlotsFixArea).reverseMarkPaid(COMPANY_ID, ORDER_ID);
        verify(dbSlotsFixArea).closeSlot(COMPANY_ID, FA_ID);
    }

    // ---------------------------------------------------------------------
    // Create
    // ---------------------------------------------------------------------

    @Test
    void aCreatedSlotCarriesTheTrimmedRequestFields() {
        when(dbSlotsFixArea.insertFixAreaSlot(anyInt(), any())).thenReturn(1);
        FixAreaSlotCreateRequest request = createRequest();
        request.setPhoneName("  Pixel 9  ");
        request.setProblem("  Cracked screen  ");
        request.setUserName_Recived("  amina  ");
        request.setStatus("  R  ");
        request.setDesc("  under warranty  ");

        service.createFixAreaSlot(COMPANY_ID, BRANCH_ID, request);

        SlotsFixArea slot = capturedInsert();
        assertEquals("Pixel 9", slot.getPhoneName());
        assertEquals("Cracked screen", slot.getProblem());
        assertEquals("amina", slot.getUserName_Recived());
        assertEquals("R", slot.getStatus());
        assertEquals("under warranty", slot.getDesc());
    }

    @Test
    void anAbsentDescriptionStaysNullRatherThanBecomingAnEmptyString() {
        // normalizeNullable trims but preserves null, so an omitted note is stored as NULL and
        // reads back as "not recorded" rather than "recorded as blank".
        when(dbSlotsFixArea.insertFixAreaSlot(anyInt(), any())).thenReturn(1);
        FixAreaSlotCreateRequest request = createRequest();
        request.setDesc(null);

        service.createFixAreaSlot(COMPANY_ID, BRANCH_ID, request);

        assertNull(capturedInsert().getDesc());
    }

    @Test
    void aBlankDescriptionIsTrimmedToAnEmptyStringNotToNull() {
        // Worth pinning as the counterpart to the above: normalizeNullable only guards null, so
        // "   " becomes "" rather than NULL, and the two are distinguishable in the column.
        when(dbSlotsFixArea.insertFixAreaSlot(anyInt(), any())).thenReturn(1);
        FixAreaSlotCreateRequest request = createRequest();
        request.setDesc("   ");

        service.createFixAreaSlot(COMPANY_ID, BRANCH_ID, request);

        assertEquals("", capturedInsert().getDesc());
    }

    @Test
    void bothDatesAreValidatedOnCreate() {
        FixAreaSlotCreateRequest badIn = createRequest();
        badIn.setDateIn("last tuesday");
        assertEquals("INVALID_DATE", assertThrows(ApiException.class, () ->
                service.createFixAreaSlot(COMPANY_ID, BRANCH_ID, badIn)).getCode());

        FixAreaSlotCreateRequest badFinished = createRequest();
        badFinished.setDateFinished("soon");
        assertEquals("INVALID_DATE", assertThrows(ApiException.class, () ->
                service.createFixAreaSlot(COMPANY_ID, BRANCH_ID, badFinished)).getCode());
    }

    @Test
    void anInsertThatWroteNoRowIsAServerError() {
        // An insert that affects nothing is not a client mistake — the row was well formed and the
        // branch matched, so 500 is the right shape here even though update answers 404.
        when(dbSlotsFixArea.insertFixAreaSlot(anyInt(), any())).thenReturn(0);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.createFixAreaSlot(COMPANY_ID, BRANCH_ID, createRequest()));

        assertEquals("FIX_AREA_CREATE_FAILED", exception.getCode());
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, exception.getStatus());
    }

    // ---------------------------------------------------------------------
    // Update
    // ---------------------------------------------------------------------

    @Test
    void anUpdateMatchingNoRowIsNotFound() {
        when(dbSlotsFixArea.updateFixAreaSlot(anyInt(), any())).thenReturn(0);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.updateFixAreaSlot(COMPANY_ID, updateRequest()));

        assertEquals("FIX_AREA_SLOT_NOT_FOUND", exception.getCode());
        assertEquals(HttpStatus.NOT_FOUND, exception.getStatus());
        verify(dbSlotsFixArea, never()).saveParts(anyInt(), anyInt(), any());
    }

    @Test
    void theFieldsUpdateDoesNotIntendToChangeArePassedAsPlaceholders() {
        // Recorded as a trap rather than a defect. The service builds a full SlotsFixArea to
        // satisfy the constructor and fills fixSlot, clientId, dateIn, phoneName and
        // userName_Recived with zeros and nulls. Nothing is lost today because the UPDATE's SET
        // clause never mentions those columns — but adding any of them to that statement would
        // silently start blanking real data, and nothing in the service would look wrong.
        when(dbSlotsFixArea.updateFixAreaSlot(anyInt(), any())).thenReturn(1);

        service.updateFixAreaSlot(COMPANY_ID, updateRequest());

        ArgumentCaptor<SlotsFixArea> slot = ArgumentCaptor.forClass(SlotsFixArea.class);
        verify(dbSlotsFixArea).updateFixAreaSlot(eq(COMPANY_ID), slot.capture());
        assertEquals(0, slot.getValue().getFixSlot());
        assertEquals(0, slot.getValue().getClientId());
        assertNull(slot.getValue().getDateIn());
        assertNull(slot.getValue().getPhoneName());
        assertNull(slot.getValue().getUserName_Recived());
    }

    @Test
    void partsAreReplacedWhenSuppliedAndLeftAloneWhenOmitted() {
        // A meaningful three-way distinction: null means "do not touch the parts list", an empty
        // list means "remove them", and a populated list replaces. Collapsing null and empty would
        // silently wipe a ticket's parts on any update that did not resend them.
        when(dbSlotsFixArea.updateFixAreaSlot(anyInt(), any())).thenReturn(1);

        FixAreaSlotUpdateRequest omitted = updateRequest();
        omitted.setUsedParts(null);
        service.updateFixAreaSlot(COMPANY_ID, omitted);
        verify(dbSlotsFixArea, never()).saveParts(anyInt(), anyInt(), any());

        List<FixAreaPart> parts = List.of();
        FixAreaSlotUpdateRequest supplied = updateRequest();
        supplied.setUsedParts(parts);
        service.updateFixAreaSlot(COMPANY_ID, supplied);
        verify(dbSlotsFixArea).saveParts(COMPANY_ID, FA_ID, parts);
    }

    @Test
    void partsAreSavedOnlyAfterTheSlotUpdateSucceeded() {
        // Ordering matters: saving parts against a ticket the update could not find would leave
        // orphaned rows keyed on a faId this branch does not own.
        when(dbSlotsFixArea.updateFixAreaSlot(anyInt(), any())).thenReturn(1);
        org.mockito.InOrder order = Mockito.inOrder(dbSlotsFixArea);

        service.updateFixAreaSlot(COMPANY_ID, updateRequest());

        order.verify(dbSlotsFixArea).updateFixAreaSlot(eq(COMPANY_ID), any());
        order.verify(dbSlotsFixArea).saveParts(eq(COMPANY_ID), eq(FA_ID), any());
    }

    // ---------------------------------------------------------------------
    // Reads
    // ---------------------------------------------------------------------

    @Test
    void aMissingTicketIsReportedRatherThanReturnedAsNull() {
        when(dbSlotsFixArea.getFixSlotById(COMPANY_ID, BRANCH_ID, FA_ID)).thenReturn(null);

        assertEquals("FIX_SLOT_NOT_FOUND", assertThrows(ApiException.class, () ->
                service.getFixSlotById(COMPANY_ID, BRANCH_ID, FA_ID)).getCode());
    }

    @Test
    void aBlankSearchReturnsNothingRatherThanScanningEveryTicket() {
        // The search is company-wide with no branch filter, so an empty query would otherwise pull
        // every repair ticket in the company.
        assertTrue(service.searchFixSlots(COMPANY_ID, null).isEmpty());
        assertTrue(service.searchFixSlots(COMPANY_ID, "   ").isEmpty());

        verify(dbSlotsFixArea, never()).searchFixAreaSlots(anyInt(), anyString());
    }

    @Test
    void aSearchWithATermIsPassedThroughUnchanged() {
        List<SlotsFixArea> results = List.of(slot());
        when(dbSlotsFixArea.searchFixAreaSlots(COMPANY_ID, "0100")).thenReturn(results);

        assertSame(results, service.searchFixSlots(COMPANY_ID, "0100"));
    }

    // ---------------------------------------------------------------------
    // Lifecycle writes
    // ---------------------------------------------------------------------

    @Test
    void markingPaidRequiresExactlyOneRowWhileReverseAndCloseAcceptMore() {
        // Recorded, not endorsed. markSlotPaidAndSave checks `rows != 1`; reverseRepairPayment and
        // closeSlot check only `rows == 0`. So a statement touching two tickets is a failure on one
        // path and a success on the other two, and the caller is told everything went fine.
        when(dbSlotsFixArea.markSlotPaidAndSave(anyInt(), anyInt(), anyInt())).thenReturn(2);
        assertEquals("FIX_AREA_SLOT_NOT_FOUND", assertThrows(ApiException.class, () ->
                service.markSlotPaidAndSave(COMPANY_ID, FA_ID, ORDER_ID)).getCode());

        when(dbSlotsFixArea.reverseMarkPaid(anyInt(), anyInt())).thenReturn(2);
        assertEquals("Repair ticket restored successfully",
                service.reverseRepairPayment(COMPANY_ID, ORDER_ID));

        when(dbSlotsFixArea.closeSlot(anyInt(), anyInt())).thenReturn(2);
        assertEquals("Repair ticket closed and parts removed", service.closeSlot(COMPANY_ID, FA_ID));
    }

    @Test
    void anOrderLinkedToNoTicketIsReportedAsNotFound() {
        when(dbSlotsFixArea.reverseMarkPaid(COMPANY_ID, ORDER_ID)).thenReturn(0);

        ApiException exception = assertThrows(ApiException.class, () ->
                service.reverseRepairPayment(COMPANY_ID, ORDER_ID));

        assertEquals("FIX_AREA_SLOT_NOT_FOUND", exception.getCode());
        assertEquals(HttpStatus.NOT_FOUND, exception.getStatus());
    }

    @Test
    void closingATicketThatDoesNotExistIsReportedAsNotFound() {
        when(dbSlotsFixArea.closeSlot(COMPANY_ID, FA_ID)).thenReturn(0);

        assertEquals("FIX_AREA_SLOT_NOT_FOUND", assertThrows(ApiException.class, () ->
                service.closeSlot(COMPANY_ID, FA_ID)).getCode());
    }

    @Test
    void theLifecycleWritesValidateTheirOwnIdentifiers() {
        // reverse and close guard their id; markSlotPaidAndSave guards only the company, so a
        // zero or negative faId reaches the statement and quietly matches nothing.
        assertThrows(IllegalArgumentException.class, () -> service.reverseRepairPayment(COMPANY_ID, 0));
        assertThrows(IllegalArgumentException.class, () -> service.closeSlot(COMPANY_ID, 0));

        when(dbSlotsFixArea.markSlotPaidAndSave(COMPANY_ID, 0, ORDER_ID)).thenReturn(0);
        assertEquals("FIX_AREA_SLOT_NOT_FOUND", assertThrows(ApiException.class, () ->
                service.markSlotPaidAndSave(COMPANY_ID, 0, ORDER_ID)).getCode());
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private SlotsFixArea capturedInsert() {
        ArgumentCaptor<SlotsFixArea> slot = ArgumentCaptor.forClass(SlotsFixArea.class);
        verify(dbSlotsFixArea).insertFixAreaSlot(eq(COMPANY_ID), slot.capture());
        return slot.getValue();
    }

    private FixAreaSlotCreateRequest createRequest() {
        FixAreaSlotCreateRequest request = new FixAreaSlotCreateRequest();
        request.setFaId(0);
        request.setFixSlot(12);
        request.setClientId(512);
        request.setDateIn("2026-09-01");
        request.setDateFinished("2026-09-05");
        request.setPhoneName("Pixel 9");
        request.setProblem("Cracked screen");
        request.setShow(true);
        request.setUserName_Recived("amina");
        request.setStatus("R");
        request.setDesc("under warranty");
        request.setBranchId(BRANCH_ID);
        request.setFees(new BigDecimal("450.00"));
        request.setImei("356938035643809");
        request.setDeviceCondition("scratched");
        request.setAccessories("case");
        return request;
    }

    private FixAreaSlotUpdateRequest updateRequest() {
        FixAreaSlotUpdateRequest request = new FixAreaSlotUpdateRequest();
        request.setFaId(FA_ID);
        request.setDateFinished("2026-09-05");
        request.setProblem("Cracked screen");
        request.setShow(true);
        request.setStatus("D");
        request.setDesc("replaced glass");
        request.setBranchId(BRANCH_ID);
        request.setFees(new BigDecimal("450.00"));
        request.setImei("356938035643809");
        request.setDeviceCondition("scratched");
        request.setAccessories("case");
        request.setUsedParts(List.of());
        return request;
    }

    private SlotsFixArea slot() {
        return new SlotsFixArea(
                FA_ID, 12, 512,
                Date.valueOf("2026-09-01"), Date.valueOf("2026-09-05"),
                "Pixel 9", "Cracked screen", true, "amina", "R", "under warranty",
                BRANCH_ID, new BigDecimal("450.00"), "356938035643809", "scratched", "case");
    }
}
