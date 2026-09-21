package com.example.valueinsoftbackend.loyalty.service;

import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosOrder;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Order;
import com.example.valueinsoftbackend.Model.OrderDetails;
import com.example.valueinsoftbackend.Model.Response.CreateOrderResult;
import com.example.valueinsoftbackend.loyalty.dto.LoyaltyAccountResponse;
import com.example.valueinsoftbackend.loyalty.dto.LoyaltyEstimateRequest;
import com.example.valueinsoftbackend.loyalty.dto.LoyaltyEstimateResponse;
import com.example.valueinsoftbackend.loyalty.dto.LoyaltyProgramConfig;
import com.example.valueinsoftbackend.loyalty.dto.LoyaltyRecordedEarn;
import com.example.valueinsoftbackend.loyalty.dto.LoyaltyRedemptionRequest;
import com.example.valueinsoftbackend.loyalty.dto.LoyaltyRedemptionResponse;
import com.example.valueinsoftbackend.loyalty.dto.LoyaltyReversalResult;
import com.example.valueinsoftbackend.loyalty.repository.LoyaltyRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the loyalty earn, redeem and reversal paths.
 *
 * <p>Points are a monetary instrument — they convert to order discounts through the reward table —
 * so the tests here are weighted towards how many points get written and where the number came
 * from. Two contracts carry the most weight. {@code recordOrderEarn} must never return null on any
 * guard path, because {@code PosSalePostingService} dereferences the result unconditionally (the
 * NPE that took out ten cases in an earlier run came from a mock returning null there). And the
 * earn amount is derived by flooring monetary units, so a config with a zero earn amount must not
 * reach the division at all.
 */
class LoyaltyServiceTest {

    private static final int COMPANY_ID = 7;
    private static final int BRANCH_ID = 3;
    private static final int CLIENT_ID = 512;
    private static final int ORDER_ID = 9001;
    private static final String CASHIER = "cashier.one";

    private LoyaltyRepository loyaltyRepository;
    private LoyaltyService service;

    @BeforeEach
    void setUp() {
        loyaltyRepository = Mockito.mock(LoyaltyRepository.class);
        service = new LoyaltyService(loyaltyRepository);

        when(loyaltyRepository.getEffectiveConfig(COMPANY_ID, BRANCH_ID)).thenReturn(activeConfig());
    }

    // ---------------------------------------------------------------------
    // recordOrderEarn: where the points number comes from
    // ---------------------------------------------------------------------

    @Test
    void clientSuppliedPointsAreWrittenVerbatimWithoutRecalculation() {
        // Recorded, not endorsed. loyaltyPointsEarned arrives on the order from the POS client and
        // is used as-is whenever it is above zero: no recalculation, no ceiling, no comparison
        // against what the configured earn rate would have produced. With earnAmount 100 and
        // earnPoints 1, a 100 EGP order should earn 1 point; the claim of 5000 is what gets stored.
        Order order = order(100);
        order.setLoyaltyPointsEarned(5000);
        stubEarnWrite();

        service.recordOrderEarn(COMPANY_ID, order, result());

        verify(loyaltyRepository).recordOrderEarn(eq(COMPANY_ID), eq(BRANCH_ID), eq(CLIENT_ID),
                eq(ORDER_ID), eq(5000), any(), eq(CASHIER), any());
    }

    @Test
    void clientSuppliedPointsAreAcceptedEvenWhileTheProgramIsPaused() {
        // The active() check sits behind `requestedPoints <= 0 &&`, so a non-zero claim skips it.
        when(loyaltyRepository.getEffectiveConfig(COMPANY_ID, BRANCH_ID)).thenReturn(pausedConfig());
        Order order = order(100);
        order.setLoyaltyPointsEarned(500);
        stubEarnWrite();

        service.recordOrderEarn(COMPANY_ID, order, result());

        verify(loyaltyRepository).recordOrderEarn(anyInt(), anyInt(), anyInt(), anyInt(),
                eq(500), any(), anyString(), nullable(Integer.class));
    }

    @Test
    void clientSuppliedPointsAreAcceptedEvenBelowTheProgramMinimum() {
        when(loyaltyRepository.getEffectiveConfig(COMPANY_ID, BRANCH_ID))
                .thenReturn(config("ACTIVE", "100", 1, "1000", 12));
        Order order = order(10);
        order.setLoyaltyPointsEarned(250);
        stubEarnWrite();

        service.recordOrderEarn(COMPANY_ID, order, result());

        verify(loyaltyRepository).recordOrderEarn(anyInt(), anyInt(), anyInt(), anyInt(),
                eq(250), any(), anyString(), nullable(Integer.class));
    }

    @Test
    void withoutAClientClaimThePointsAreComputedFromTheConfiguredRate() {
        Order order = order(250);
        order.setLoyaltyPointsEarned(0);
        stubEarnWrite();

        service.recordOrderEarn(COMPANY_ID, order, result());

        // 250 / 100 = 2 whole units, 2 * 1 point.
        verify(loyaltyRepository).recordOrderEarn(anyInt(), anyInt(), anyInt(), anyInt(),
                eq(2), any(), anyString(), nullable(Integer.class));
    }

    @Test
    void aNegativeClientClaimIsClampedToZeroAndFallsBackToTheConfiguredRate() {
        Order order = order(250);
        order.setLoyaltyPointsEarned(-5000);
        stubEarnWrite();

        service.recordOrderEarn(COMPANY_ID, order, result());

        verify(loyaltyRepository).recordOrderEarn(anyInt(), anyInt(), anyInt(), anyInt(),
                eq(2), any(), anyString(), nullable(Integer.class));
    }

    @Test
    void earnedPointsFloorThePartialMonetaryUnit() {
        when(loyaltyRepository.getEffectiveConfig(COMPANY_ID, BRANCH_ID))
                .thenReturn(config("ACTIVE", "100", 3, "0", 12));
        Order order = order(299);
        stubEarnWrite();

        service.recordOrderEarn(COMPANY_ID, order, result());

        // 299 / 100 floors to 2 units, 2 * 3 points. The trailing 99 earns nothing.
        verify(loyaltyRepository).recordOrderEarn(anyInt(), anyInt(), anyInt(), anyInt(),
                eq(6), any(), anyString(), nullable(Integer.class));
    }

    @Test
    void anOrderBelowASingleEarnUnitIsNotWrittenToTheLedgerAtAll() {
        Order order = order(99);

        LoyaltyRecordedEarn earn = service.recordOrderEarn(COMPANY_ID, order, result());

        assertNotNull(earn);
        assertEquals(0, earn.pointsEarned());
        assertFalse(earn.inserted());
        verify(loyaltyRepository, never()).recordOrderEarn(anyInt(), anyInt(), anyInt(), anyInt(),
                anyInt(), any(), anyString(), any());
    }

    @Test
    void aZeroEarnAmountConfigEarnsNothingRatherThanDividingByZero() {
        // divideToIntegralValue by zero throws ArithmeticException, which would surface as a 500
        // on the sale path. The signum guard in calculateEarnPoints is what prevents it.
        when(loyaltyRepository.getEffectiveConfig(COMPANY_ID, BRANCH_ID))
                .thenReturn(config("ACTIVE", "0", 5, "0", 12));
        Order order = order(500);

        LoyaltyRecordedEarn earn = service.recordOrderEarn(COMPANY_ID, order, result());

        assertEquals(0, earn.pointsEarned());
        assertFalse(earn.inserted());
    }

    @Test
    void theDiscountedNetAmountIsWhatEarnsPointsNotTheGrossOrderTotal() {
        Order order = order(1000);
        order.setLoyaltyNetAmount(new BigDecimal("250.00"));
        stubEarnWrite();

        service.recordOrderEarn(COMPANY_ID, order, result());

        ArgumentCaptor<BigDecimal> monetary = ArgumentCaptor.forClass(BigDecimal.class);
        verify(loyaltyRepository).recordOrderEarn(anyInt(), anyInt(), anyInt(), anyInt(),
                eq(2), monetary.capture(), anyString(), nullable(Integer.class));
        assertEquals(0, monetary.getValue().compareTo(new BigDecimal("250")));
    }

    @Test
    void anAbsentNetAmountFallsBackToTheOrderTotal() {
        Order order = order(300);
        order.setLoyaltyNetAmount(null);
        stubEarnWrite();

        service.recordOrderEarn(COMPANY_ID, order, result());

        ArgumentCaptor<BigDecimal> monetary = ArgumentCaptor.forClass(BigDecimal.class);
        verify(loyaltyRepository).recordOrderEarn(anyInt(), anyInt(), anyInt(), anyInt(),
                anyInt(), monetary.capture(), anyString(), nullable(Integer.class));
        assertEquals(0, monetary.getValue().compareTo(new BigDecimal("300")));
    }

    @Test
    void aNegativeNetAmountIsClampedToZeroBeforeItCanEarnAnything() {
        Order order = order(300);
        order.setLoyaltyNetAmount(new BigDecimal("-500.00"));

        LoyaltyRecordedEarn earn = service.recordOrderEarn(COMPANY_ID, order, result());

        assertEquals(0, earn.pointsEarned());
        verify(loyaltyRepository, never()).recordOrderEarn(anyInt(), anyInt(), anyInt(), anyInt(),
                anyInt(), any(), anyString(), any());
    }

    @Test
    void theConfiguredExpiryWindowIsForwardedToTheLedgerWrite() {
        // Dropping this would silently make every point immortal, and the liability never ages out.
        when(loyaltyRepository.getEffectiveConfig(COMPANY_ID, BRANCH_ID))
                .thenReturn(config("ACTIVE", "100", 1, "0", 18));
        Order order = order(500);
        stubEarnWrite();

        service.recordOrderEarn(COMPANY_ID, order, result());

        verify(loyaltyRepository).recordOrderEarn(anyInt(), anyInt(), anyInt(), anyInt(),
                anyInt(), any(), anyString(), eq(18));
    }

    @Test
    void aPausedProgramEarnsNothingWhenThereIsNoClientClaim() {
        when(loyaltyRepository.getEffectiveConfig(COMPANY_ID, BRANCH_ID)).thenReturn(pausedConfig());
        Order order = order(500);

        LoyaltyRecordedEarn earn = service.recordOrderEarn(COMPANY_ID, order, result());

        assertEquals(0, earn.pointsEarned());
        assertEquals(CLIENT_ID, earn.clientId());
        verify(loyaltyRepository, never()).recordOrderEarn(anyInt(), anyInt(), anyInt(), anyInt(),
                anyInt(), any(), anyString(), any());
    }

    @Test
    void anOrderBelowTheProgramMinimumEarnsNothingWhenThereIsNoClientClaim() {
        when(loyaltyRepository.getEffectiveConfig(COMPANY_ID, BRANCH_ID))
                .thenReturn(config("ACTIVE", "100", 1, "1000", 12));
        Order order = order(500);

        LoyaltyRecordedEarn earn = service.recordOrderEarn(COMPANY_ID, order, result());

        assertEquals(0, earn.pointsEarned());
        assertFalse(earn.inserted());
    }

    @Test
    void everyRecordOrderEarnGuardPathReturnsARecordRatherThanNull() {
        // PosSalePostingService dereferences this result with no null check, so a guard path that
        // returns null is an NPE on the sale path rather than a skipped earn.
        when(loyaltyRepository.getEffectiveConfig(COMPANY_ID, BRANCH_ID)).thenReturn(pausedConfig());

        assertNotNull(service.recordOrderEarn(COMPANY_ID, null, result()));
        assertNotNull(service.recordOrderEarn(COMPANY_ID, order(500), null));
        assertNotNull(service.recordOrderEarn(COMPANY_ID, order(500, 0), result()));
        assertNotNull(service.recordOrderEarn(COMPANY_ID, order(0), result()));
        assertNotNull(service.recordOrderEarn(COMPANY_ID, order(500), result()));
    }

    @Test
    void aNullOrderReportsAZeroClientIdRatherThanThrowing() {
        LoyaltyRecordedEarn earn = service.recordOrderEarn(COMPANY_ID, null, result());

        assertEquals(0, earn.clientId());
        assertEquals(0, earn.pointsEarned());
        assertFalse(earn.inserted());
        verify(loyaltyRepository, never()).getEffectiveConfig(anyInt(), anyInt());
    }

    @Test
    void aWalkInSaleEarnsNothingAndNeverReadsTheConfig() {
        LoyaltyRecordedEarn earn = service.recordOrderEarn(COMPANY_ID, order(500, 0), result());

        assertEquals(0, earn.pointsEarned());
        verify(loyaltyRepository, never()).getEffectiveConfig(anyInt(), anyInt());
    }

    // ---------------------------------------------------------------------
    // estimate
    // ---------------------------------------------------------------------

    @Test
    void estimateAsksForACustomerBeforeQuotingPoints() {
        LoyaltyEstimateResponse response = service.estimate(COMPANY_ID,
                new LoyaltyEstimateRequest(BRANCH_ID, 0, new BigDecimal("500.00")));

        assertFalse(response.eligible());
        assertEquals(0, response.projectedEarnPoints());
        assertEquals("Select a customer to earn loyalty points.", response.message());
    }

    @Test
    void estimateReportsAPausedProgramWhileStillShowingTheCustomersBalance() {
        // The cashier needs the balance even when earning is off, so it can still be redeemed.
        when(loyaltyRepository.getEffectiveConfig(COMPANY_ID, BRANCH_ID)).thenReturn(pausedConfig());
        when(loyaltyRepository.getOrCreateAccount(COMPANY_ID, BRANCH_ID, CLIENT_ID))
                .thenReturn(account(340));

        LoyaltyEstimateResponse response = service.estimate(COMPANY_ID,
                new LoyaltyEstimateRequest(BRANCH_ID, CLIENT_ID, new BigDecimal("500.00")));

        assertFalse(response.eligible());
        assertEquals(0, response.projectedEarnPoints());
        assertEquals(340, response.currentAvailablePoints());
        assertEquals("Loyalty points are paused for this branch.", response.message());
    }

    @Test
    void estimateBelowTheMinimumStillShowsTheCustomersBalance() {
        when(loyaltyRepository.getEffectiveConfig(COMPANY_ID, BRANCH_ID))
                .thenReturn(config("ACTIVE", "100", 1, "1000", 12));
        when(loyaltyRepository.getOrCreateAccount(COMPANY_ID, BRANCH_ID, CLIENT_ID))
                .thenReturn(account(75));

        LoyaltyEstimateResponse response = service.estimate(COMPANY_ID,
                new LoyaltyEstimateRequest(BRANCH_ID, CLIENT_ID, new BigDecimal("500.00")));

        assertFalse(response.eligible());
        assertEquals(75, response.currentAvailablePoints());
        assertEquals("Order total is below the loyalty minimum.", response.message());
    }

    @Test
    void estimateProjectsPointsAndLabelsThemWithTheConfiguredName() {
        when(loyaltyRepository.getEffectiveConfig(COMPANY_ID, BRANCH_ID))
                .thenReturn(config("ACTIVE", "100", 2, "0", 12));
        when(loyaltyRepository.getOrCreateAccount(COMPANY_ID, BRANCH_ID, CLIENT_ID))
                .thenReturn(account(10));

        LoyaltyEstimateResponse response = service.estimate(COMPANY_ID,
                new LoyaltyEstimateRequest(BRANCH_ID, CLIENT_ID, new BigDecimal("450.00")));

        assertTrue(response.eligible());
        assertEquals(8, response.projectedEarnPoints());
        assertEquals(10, response.currentAvailablePoints());
        assertTrue(response.message().contains("stars"), "expected the configured points name");
    }

    @Test
    void anEstimateThatEarnsNothingIsNotMarkedEligible() {
        when(loyaltyRepository.getOrCreateAccount(COMPANY_ID, BRANCH_ID, CLIENT_ID))
                .thenReturn(account(10));

        LoyaltyEstimateResponse response = service.estimate(COMPANY_ID,
                new LoyaltyEstimateRequest(BRANCH_ID, CLIENT_ID, new BigDecimal("99.00")));

        assertFalse(response.eligible());
        assertEquals(0, response.projectedEarnPoints());
        assertEquals("No points earned for this order.", response.message());
    }

    @Test
    void aMissingAccountDuringEstimateReadsAsAZeroBalance() {
        when(loyaltyRepository.getOrCreateAccount(COMPANY_ID, BRANCH_ID, CLIENT_ID)).thenReturn(null);

        LoyaltyEstimateResponse response = service.estimate(COMPANY_ID,
                new LoyaltyEstimateRequest(BRANCH_ID, CLIENT_ID, new BigDecimal("500.00")));

        assertEquals(0, response.currentAvailablePoints());
    }

    @Test
    void aNullNetAmountOnAnEstimateIsTreatedAsZero() {
        when(loyaltyRepository.getOrCreateAccount(COMPANY_ID, BRANCH_ID, CLIENT_ID))
                .thenReturn(account(10));

        LoyaltyEstimateResponse response = service.estimate(COMPANY_ID,
                new LoyaltyEstimateRequest(BRANCH_ID, CLIENT_ID, null));

        assertFalse(response.eligible());
        assertEquals(0, response.projectedEarnPoints());
    }

    @Test
    void estimatingCreatesTheLoyaltyAccountAsASideEffect() {
        // Recorded, not endorsed: getOrCreateAccount writes, so a read-shaped estimate inserts an
        // account row. The method is not @Transactional either, so that insert commits on its own
        // even when the surrounding sale is later abandoned.
        when(loyaltyRepository.getOrCreateAccount(COMPANY_ID, BRANCH_ID, CLIENT_ID))
                .thenReturn(account(10));

        service.estimate(COMPANY_ID, new LoyaltyEstimateRequest(BRANCH_ID, CLIENT_ID, new BigDecimal("500.00")));

        verify(loyaltyRepository).getOrCreateAccount(COMPANY_ID, BRANCH_ID, CLIENT_ID);
    }

    @Test
    void estimateRejectsANonPositiveBranch() {
        assertThrows(IllegalArgumentException.class, () ->
                service.estimate(COMPANY_ID, new LoyaltyEstimateRequest(0, CLIENT_ID, BigDecimal.TEN)));
    }

    // ---------------------------------------------------------------------
    // Redemption: reserve, release, confirm
    // ---------------------------------------------------------------------

    @Test
    void anUnavailableRedemptionBecomesAConflictWithItsOwnCode() {
        when(loyaltyRepository.reserveRedemption(anyInt(), anyInt(), anyInt(), any(), any(),
                any(), any(), anyString()))
                .thenThrow(new IllegalStateException("Not enough points."));

        ApiException exception = assertThrows(ApiException.class, () ->
                service.reserveRedemption(COMPANY_ID, redemptionRequest(), CASHIER));

        assertEquals("LOYALTY_REDEMPTION_NOT_AVAILABLE", exception.getCode());
        assertEquals(HttpStatus.CONFLICT, exception.getStatus());
        assertEquals("Not enough points.", exception.getMessage());
    }

    @Test
    void aMissingReservationOnReleaseBecomesANotFound() {
        when(loyaltyRepository.releaseRedemption(anyInt(), anyInt(), anyLong(), anyString()))
                .thenThrow(new IllegalStateException("Loyalty redemption was not found."));

        ApiException exception = assertThrows(ApiException.class, () ->
                service.releaseRedemption(COMPANY_ID, BRANCH_ID, 88L, CASHIER));

        assertEquals("LOYALTY_REDEMPTION_NOT_FOUND", exception.getCode());
        assertEquals(HttpStatus.NOT_FOUND, exception.getStatus());
    }

    @Test
    void aFailedConfirmationBecomesAConflictDistinctFromReserveAndRelease() {
        // Three sibling methods translate the same IllegalStateException to three different codes.
        // The mobile client branches on them, so a copy-paste between the catch blocks matters.
        Order order = order(500);
        order.setLoyaltyRedemptionId(77L);
        when(loyaltyRepository.confirmRedemption(anyInt(), anyInt(), anyInt(), anyLong(),
                anyInt(), anyString()))
                .thenThrow(new IllegalStateException("Loyalty redemption is already confirmed."));

        ApiException exception = assertThrows(ApiException.class, () ->
                service.confirmOrderRedemption(COMPANY_ID, order, result()));

        assertEquals("LOYALTY_REDEMPTION_CONFIRM_FAILED", exception.getCode());
        assertEquals(HttpStatus.CONFLICT, exception.getStatus());
    }

    @Test
    void confirmingRedemptionForwardsTheOrderIdSoTheReservationCanBeTiedToTheSale() {
        Order order = order(500);
        order.setLoyaltyRedemptionId(77L);
        when(loyaltyRepository.confirmRedemption(COMPANY_ID, BRANCH_ID, CLIENT_ID, 77L, ORDER_ID, CASHIER))
                .thenReturn(redemptionResponse("CONFIRMED"));

        LoyaltyRedemptionResponse response = service.confirmOrderRedemption(COMPANY_ID, order, result());

        assertEquals("CONFIRMED", response.status());
        verify(loyaltyRepository).confirmRedemption(COMPANY_ID, BRANCH_ID, CLIENT_ID, 77L, ORDER_ID, CASHIER);
    }

    @Test
    void confirmOrderRedemptionReturnsNullWhenTheOrderCarriesNoReservation() {
        // Deliberate asymmetry worth knowing: this method returns null for "nothing to do", while
        // recordOrderEarn returns a zeroed record. A caller must null-check one and not the other.
        assertNull(service.confirmOrderRedemption(COMPANY_ID, order(500), result()));
        assertNull(service.confirmOrderRedemption(COMPANY_ID, null, result()));
        assertNull(service.confirmOrderRedemption(COMPANY_ID, order(500), null));

        Order zeroReservation = order(500);
        zeroReservation.setLoyaltyRedemptionId(0L);
        assertNull(service.confirmOrderRedemption(COMPANY_ID, zeroReservation, result()));

        verify(loyaltyRepository, never()).confirmRedemption(anyInt(), anyInt(), anyInt(), anyLong(),
                anyInt(), anyString());
    }

    @Test
    void aNegativeOrderNetAmountIsClampedBeforeReservingAReward() {
        when(loyaltyRepository.reserveRedemption(anyInt(), anyInt(), anyInt(), any(), any(),
                any(), any(), anyString()))
                .thenReturn(redemptionResponse("RESERVED"));

        service.reserveRedemption(COMPANY_ID,
                new LoyaltyRedemptionRequest(BRANCH_ID, CLIENT_ID, 4L,
                        new BigDecimal("-250.00"), 100, new BigDecimal("10.00")),
                CASHIER);

        ArgumentCaptor<BigDecimal> netAmount = ArgumentCaptor.forClass(BigDecimal.class);
        verify(loyaltyRepository).reserveRedemption(anyInt(), anyInt(), anyInt(), any(),
                netAmount.capture(), any(), any(), anyString());
        assertEquals(0, netAmount.getValue().compareTo(BigDecimal.ZERO));
    }

    @Test
    void reserveRedemptionRejectsANonPositiveClient() {
        assertThrows(IllegalArgumentException.class, () ->
                service.reserveRedemption(COMPANY_ID,
                        new LoyaltyRedemptionRequest(BRANCH_ID, 0, 4L, BigDecimal.TEN, 10, BigDecimal.ONE),
                        CASHIER));

        verify(loyaltyRepository, never()).reserveRedemption(anyInt(), anyInt(), anyInt(), any(),
                any(), any(), any(), anyString());
    }

    @Test
    void theRequestedPointsAndDiscountAreForwardedUnchangedForTheRepositoryToValidate() {
        // The service does not second-guess these two; the reward's own points cost and discount
        // are checked under the account lock in the repository. Pinned so that moving the check
        // here, or dropping it there, is a visible change rather than a silent one.
        when(loyaltyRepository.reserveRedemption(anyInt(), anyInt(), anyInt(), any(), any(),
                any(), any(), anyString()))
                .thenReturn(redemptionResponse("RESERVED"));

        service.reserveRedemption(COMPANY_ID,
                new LoyaltyRedemptionRequest(BRANCH_ID, CLIENT_ID, 4L,
                        new BigDecimal("500.00"), 999999, new BigDecimal("99999.00")),
                CASHIER);

        verify(loyaltyRepository).reserveRedemption(eq(COMPANY_ID), eq(BRANCH_ID), eq(CLIENT_ID),
                eq(4L), any(), eq(999999), eq(new BigDecimal("99999.00")), eq(CASHIER));
    }

    // ---------------------------------------------------------------------
    // Returns
    // ---------------------------------------------------------------------

    @Test
    void aReturnOnAWalkInSaleReversesNothing() {
        LoyaltyReversalResult nullContext = service.reverseOrderDetailReturn(
                COMPANY_ID, BRANCH_ID, null, 100, true);
        LoyaltyReversalResult nullClient = service.reverseOrderDetailReturn(
                COMPANY_ID, BRANCH_ID, context(null, 500), 100, true);
        LoyaltyReversalResult zeroClient = service.reverseOrderDetailReturn(
                COMPANY_ID, BRANCH_ID, context(0, 500), 100, true);

        assertEquals(0, nullContext.earnedPointsReversed());
        assertEquals(0, nullClient.earnedPointsReversed());
        assertEquals(0, zeroClient.earnedPointsReversed());
        assertFalse(nullContext.inserted());
        verify(loyaltyRepository, never()).reverseForReturn(anyInt(), anyInt(), anyInt(), anyInt(),
                anyInt(), any(), any(), Mockito.anyBoolean(), nullable(String.class));
    }

    @Test
    void aNegativeRefundAndOrderTotalAreBothClampedToZero() {
        when(loyaltyRepository.reverseForReturn(anyInt(), anyInt(), anyInt(), anyInt(), anyInt(),
                any(), any(), Mockito.anyBoolean(), nullable(String.class)))
                .thenReturn(new LoyaltyReversalResult(0, 0, false));

        service.reverseOrderDetailReturn(COMPANY_ID, BRANCH_ID, context(CLIENT_ID, -800), -400, false);

        ArgumentCaptor<BigDecimal> refund = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<BigDecimal> originalTotal = ArgumentCaptor.forClass(BigDecimal.class);
        verify(loyaltyRepository).reverseForReturn(anyInt(), anyInt(), anyInt(), anyInt(), anyInt(),
                refund.capture(), originalTotal.capture(), Mockito.anyBoolean(), nullable(String.class));
        assertEquals(0, refund.getValue().compareTo(BigDecimal.ZERO));
        assertEquals(0, originalTotal.getValue().compareTo(BigDecimal.ZERO));
    }

    @Test
    void aFullReturnFlagAndTheOrderIdentifiersReachTheReversal() {
        when(loyaltyRepository.reverseForReturn(anyInt(), anyInt(), anyInt(), anyInt(), anyInt(),
                any(), any(), Mockito.anyBoolean(), nullable(String.class)))
                .thenReturn(new LoyaltyReversalResult(4, 100, true));

        LoyaltyReversalResult reversal = service.reverseOrderDetailReturn(
                COMPANY_ID, BRANCH_ID, context(CLIENT_ID, 600), 600, true);

        assertEquals(4, reversal.earnedPointsReversed());
        assertEquals(100, reversal.redeemedPointsRestored());
        assertTrue(reversal.inserted());
        verify(loyaltyRepository).reverseForReturn(eq(COMPANY_ID), eq(BRANCH_ID), eq(CLIENT_ID),
                eq(ORDER_ID), eq(4400), any(), any(), eq(true), eq(CASHIER));
    }

    @Test
    void aRepositoryFailureDuringReversalIsNotTranslatedIntoAnApiException() {
        // Recorded, not endorsed. reserve, release and confirm each wrap IllegalStateException in a
        // coded ApiException; this method has no catch, so the same failure escapes raw and the
        // global handler renders it as a 500 with no loyalty-specific code for the client to read.
        when(loyaltyRepository.reverseForReturn(anyInt(), anyInt(), anyInt(), anyInt(), anyInt(),
                any(), any(), Mockito.anyBoolean(), nullable(String.class)))
                .thenThrow(new IllegalStateException("Loyalty ledger row was already reversed."));

        assertThrows(IllegalStateException.class, () ->
                service.reverseOrderDetailReturn(COMPANY_ID, BRANCH_ID, context(CLIENT_ID, 600), 600, true));
    }

    // ---------------------------------------------------------------------
    // Reads, config and rewards: tenant guards
    // ---------------------------------------------------------------------

    @Test
    void everyTenantScopedReadRejectsANonPositiveIdentifier() {
        assertThrows(IllegalArgumentException.class, () ->
                service.getOrCreateAccount(0, BRANCH_ID, CLIENT_ID));
        assertThrows(IllegalArgumentException.class, () ->
                service.getOrCreateAccount(COMPANY_ID, 0, CLIENT_ID));
        assertThrows(IllegalArgumentException.class, () ->
                service.getOrCreateAccount(COMPANY_ID, BRANCH_ID, 0));
        assertThrows(IllegalArgumentException.class, () ->
                service.ledgerForClient(COMPANY_ID, BRANCH_ID, 0, 50));
        assertThrows(IllegalArgumentException.class, () ->
                service.getEffectiveConfig(COMPANY_ID, 0));
        assertThrows(IllegalArgumentException.class, () ->
                service.listAllRewards(0, BRANCH_ID));
    }

    @Test
    void theLedgerLimitIsForwardedWithoutAnUpperBound() {
        // Unlike FinanceJournalService, which rejects a limit above 200, nothing here caps it.
        // Pinned as-is so that adding a clamp is a deliberate change.
        when(loyaltyRepository.listLedgerByClient(COMPANY_ID, BRANCH_ID, CLIENT_ID, 1_000_000))
                .thenReturn(List.of());

        service.ledgerForClient(COMPANY_ID, BRANCH_ID, CLIENT_ID, 1_000_000);

        verify(loyaltyRepository).listLedgerByClient(COMPANY_ID, BRANCH_ID, CLIENT_ID, 1_000_000);
    }

    @Test
    void rewardWritesAreScopedToTheCompanyAndPassedStraightThrough() {
        service.deleteReward(COMPANY_ID, 12L);
        verify(loyaltyRepository).deleteReward(COMPANY_ID, 12L);

        assertThrows(IllegalArgumentException.class, () -> service.deleteReward(0, 12L));
        assertThrows(IllegalArgumentException.class, () -> service.updateConfig(0, activeConfig()));
    }

    @Test
    void aBranchWideConfigUpdateIsAllowedWithoutABranchIdentifier() {
        // branchId is nullable on the config: a null branch is the company-wide default row, so
        // updateConfig deliberately validates only the company.
        LoyaltyProgramConfig companyWide = new LoyaltyProgramConfig(1L, null, "ACTIVE", "points",
                new BigDecimal("100.00"), 1, BigDecimal.ZERO, 12);

        service.updateConfig(COMPANY_ID, companyWide);

        verify(loyaltyRepository).updateConfig(COMPANY_ID, companyWide);
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private LoyaltyProgramConfig activeConfig() {
        return config("ACTIVE", "100", 1, "0", 12);
    }

    private LoyaltyProgramConfig pausedConfig() {
        return config("PAUSED", "100", 1, "0", 12);
    }

    private LoyaltyProgramConfig config(String status,
                                        String earnAmount,
                                        int earnPoints,
                                        String minEligibleAmount,
                                        Integer expiryMonths) {
        return new LoyaltyProgramConfig(
                1L,
                BRANCH_ID,
                status,
                "stars",
                new BigDecimal(earnAmount),
                earnPoints,
                new BigDecimal(minEligibleAmount),
                expiryMonths);
    }

    private LoyaltyAccountResponse account(int availablePoints) {
        return new LoyaltyAccountResponse(
                55L, CLIENT_ID, "Nadia Kamel", "01000000000", "ACTIVE",
                availablePoints, 0, availablePoints, 0, 0, "Silver", null,
                "stars", 1, new BigDecimal("100.00"));
    }

    private LoyaltyRedemptionRequest redemptionRequest() {
        return new LoyaltyRedemptionRequest(BRANCH_ID, CLIENT_ID, 4L,
                new BigDecimal("500.00"), 100, new BigDecimal("10.00"));
    }

    private LoyaltyRedemptionResponse redemptionResponse(String status) {
        return new LoyaltyRedemptionResponse(77L, 4L, "100 stars = 10 LE", status,
                100, new BigDecimal("10.00"), "ok");
    }

    private Order order(int orderTotal) {
        return order(orderTotal, CLIENT_ID);
    }

    private Order order(int orderTotal, int clientId) {
        return new Order(
                0,
                new Timestamp(System.currentTimeMillis()),
                "Nadia Kamel",
                "cash",
                0,
                orderTotal,
                CASHIER,
                BRANCH_ID,
                clientId,
                orderTotal,
                0,
                new ArrayList<OrderDetails>());
    }

    private CreateOrderResult result() {
        return new CreateOrderResult(ORDER_ID, "R-000019", false, 4,
                new Timestamp(System.currentTimeMillis()));
    }

    /**
     * Lets the earn write through with a plausible record. Deliberately a real record rather than a
     * mock: building a mock inside thenReturn is what produced the UnfinishedStubbingException that
     * took out four whole test classes in an earlier run.
     */
    private void stubEarnWrite() {
        when(loyaltyRepository.recordOrderEarn(anyInt(), anyInt(), anyInt(), anyInt(), anyInt(),
                any(), anyString(), nullable(Integer.class)))
                .thenReturn(new LoyaltyRecordedEarn(55L, CLIENT_ID, 1, true));
    }

    private DbPosOrder.OrderBounceBackContext context(Integer clientId, int orderTotal) {
        return new DbPosOrder.OrderBounceBackContext(
                4400,
                ORDER_ID,
                1,
                orderTotal,
                31,
                0,
                CASHIER,
                clientId,
                0,
                orderTotal,
                0,
                false);
    }
}
