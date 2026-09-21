package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.DatabaseRequests.DbUserPerformance;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Response.UserPerformanceResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A salesperson's own performance over a rolling window.
 *
 * <p>Almost all of the behaviour here is date arithmetic, and none of it is visible in the
 * response except through the two dates it prints — so the tests mostly capture the
 * {@code LocalDateTime} bounds handed to the repository and assert on those directly.
 *
 * <p>Three properties carry the weight. The window is half-open, {@code [from, to)}, with
 * {@code to} being tomorrow's midnight, so the printed {@code endDate} has to subtract a day to
 * read as an inclusive date. The comparison window is derived by subtracting the current window's
 * own duration, which makes the two exactly equal in length and adjacent without overlapping —
 * get that wrong and every percentage on the dashboard is comparing unequal periods. And
 * {@code percentChange} has to answer something sensible when the previous period was zero, which
 * is the common case for a new salesperson.
 *
 * <p>Two things were checked and are not problems. The {@code @Cacheable} key omits the date even
 * though every range is relative to {@code LocalDate.now()}, but the TTL is 60 seconds, so the
 * worst case is a minute of yesterday's "TODAY" just after midnight. And the service applies no
 * tenant guard, which is fine because nothing reaches it from a caller: {@code UserController}
 * derives the user name from the principal and the company and branch from that user's own row,
 * so there is no supplied identifier to validate. The annotation itself is inert in these tests —
 * without a Spring proxy the method simply runs.
 */
class UserPerformanceServiceTest {

    private static final int COMPANY_ID = 7;
    private static final int BRANCH_ID = 3;
    private static final String SALES_USER = "amina";

    private DbUserPerformance dbUserPerformance;
    private UserPerformanceService service;

    @BeforeEach
    void setUp() {
        dbUserPerformance = Mockito.mock(DbUserPerformance.class);
        service = new UserPerformanceService(dbUserPerformance);

        when(dbUserPerformance.getTotals(anyInt(), anyInt(), anyString(), any(), any()))
                .thenReturn(totals(0, 0));
        when(dbUserPerformance.getSeries(anyInt(), anyInt(), anyString(), any(), any(), anyString()))
                .thenReturn(List.of());
    }

    // ---------------------------------------------------------------------
    // Period vocabulary
    // ---------------------------------------------------------------------

    @Test
    void anAbsentPeriodDefaultsToToday() {
        assertEquals("TODAY", service.getPerformance(COMPANY_ID, BRANCH_ID, SALES_USER, null).getPeriod());
        assertEquals("TODAY", service.getPerformance(COMPANY_ID, BRANCH_ID, SALES_USER, "   ").getPeriod());
    }

    @Test
    void thePeriodIsCaseInsensitiveAndTrimmed() {
        assertEquals("WEEK", service.getPerformance(COMPANY_ID, BRANCH_ID, SALES_USER, "  week  ").getPeriod());
        assertEquals("QUARTER", service.getPerformance(COMPANY_ID, BRANCH_ID, SALES_USER, "Quarter").getPeriod());
    }

    @Test
    void anUnknownPeriodIsRefusedRatherThanSilentlyTreatedAsToday() {
        // The default for absent is TODAY, so falling back to it on an unrecognised value would
        // hide a client typo behind plausible-looking data.
        ApiException exception = assertThrows(ApiException.class, () ->
                service.getPerformance(COMPANY_ID, BRANCH_ID, SALES_USER, "FORTNIGHT"));

        assertEquals("INVALID_PERIOD", exception.getCode());
        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
    }

    @Test
    void everyAdvertisedPeriodIsAccepted() {
        for (String period : List.of("TODAY", "WEEK", "MONTH", "QUARTER", "YEAR")) {
            assertEquals(period,
                    service.getPerformance(COMPANY_ID, BRANCH_ID, SALES_USER, period).getPeriod(),
                    period + " should be a valid period");
        }
    }

    @Test
    void eachPeriodCarriesItsOwnHumanLabel() {
        assertEquals("Today", label("TODAY"));
        assertEquals("Last 7 days", label("WEEK"));
        assertEquals("Last 30 days", label("MONTH"));
        assertEquals("Last 3 months", label("QUARTER"));
        assertEquals("Last 12 months", label("YEAR"));
    }

    // ---------------------------------------------------------------------
    // The window
    // ---------------------------------------------------------------------

    @Test
    void theWindowEndsAtTomorrowMidnightSoTodaySalesAreIncluded() {
        // Half-open on an exclusive end: anything up to the last second of today counts. An
        // inclusive end at today's midnight would drop the whole of today's trading.
        LocalDateTime to = capturedCurrentWindow("TODAY")[1];

        assertEquals(LocalDate.now().plusDays(1).atStartOfDay(), to);
    }

    @Test
    void aSevenDayWeekEndsTodayAndStartsSixDaysBack() {
        LocalDateTime[] window = capturedCurrentWindow("WEEK");

        assertEquals(LocalDate.now().minusDays(6).atStartOfDay(), window[0]);
        assertEquals(7, Duration.between(window[0], window[1]).toDays());
    }

    @Test
    void aThirtyDayMonthEndsTodayAndStartsTwentyNineDaysBack() {
        LocalDateTime[] window = capturedCurrentWindow("MONTH");

        assertEquals(LocalDate.now().minusDays(29).atStartOfDay(), window[0]);
        assertEquals(30, Duration.between(window[0], window[1]).toDays());
    }

    @Test
    void aYearIsExactlyThreeHundredAndSixtyFiveDays() {
        LocalDateTime[] window = capturedCurrentWindow("YEAR");

        // minusYears(1).plusDays(1) — the plusDays is what makes it 365 rather than 366.
        assertEquals(365, Duration.between(window[0], window[1]).toDays());
    }

    @Test
    void theQuarterWindowIsOneDayLongerThanTheOthersPattern() {
        // Recorded, not endorsed. WEEK, MONTH and YEAR all compensate for the exclusive end —
        // minusDays(6), minusDays(29), minusYears(1).plusDays(1) — so they span exactly 7, 30 and
        // 365 days. QUARTER is minusMonths(3) with no plusDays, so it spans three calendar months
        // *plus a day*. Harmless in isolation, but it means the previous-period comparison for a
        // quarter is also shifted by a day, and the inconsistency is invisible unless measured.
        LocalDateTime[] window = capturedCurrentWindow("QUARTER");

        LocalDate today = LocalDate.now();
        long expectedIfConsistent = Duration.between(
                today.minusMonths(3).plusDays(1).atStartOfDay(),
                today.plusDays(1).atStartOfDay()).toDays();
        long actual = Duration.between(window[0], window[1]).toDays();

        assertEquals(today.minusMonths(3).atStartOfDay(), window[0]);
        assertEquals(expectedIfConsistent + 1, actual);
    }

    @Test
    void theBucketGranularityCoarsensAsTheWindowWidens() {
        // An hourly series over a year would be 8,760 points; a monthly one over a day would be
        // one. The pairing is what keeps the chart readable at every zoom level.
        assertEquals("hour", capturedBucketUnit("TODAY"));
        assertEquals("day", capturedBucketUnit("WEEK"));
        assertEquals("day", capturedBucketUnit("MONTH"));
        assertEquals("week", capturedBucketUnit("QUARTER"));
        assertEquals("month", capturedBucketUnit("YEAR"));
    }

    @Test
    void thePrintedEndDateConvertsTheExclusiveBoundBackToAnInclusiveDay() {
        // to is tomorrow midnight, so the label has to subtract a day or every report would claim
        // to cover a day that has not happened yet.
        UserPerformanceResponse response =
                service.getPerformance(COMPANY_ID, BRANCH_ID, SALES_USER, "WEEK");

        assertEquals(LocalDate.now().toString(), response.getEndDate());
        assertEquals(LocalDate.now().minusDays(6).toString(), response.getStartDate());
    }

    // ---------------------------------------------------------------------
    // The comparison window
    // ---------------------------------------------------------------------

    @Test
    void thePreviousWindowIsTheSameLengthAndSitsImmediatelyBefore() {
        // Both properties matter: unequal lengths make the percentage meaningless, and an overlap
        // would count the same orders on both sides of the comparison.
        service.getPerformance(COMPANY_ID, BRANCH_ID, SALES_USER, "MONTH");

        ArgumentCaptor<LocalDateTime> from = ArgumentCaptor.forClass(LocalDateTime.class);
        ArgumentCaptor<LocalDateTime> to = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(dbUserPerformance, Mockito.times(2))
                .getTotals(eq(COMPANY_ID), eq(BRANCH_ID), eq(SALES_USER), from.capture(), to.capture());

        LocalDateTime currentFrom = from.getAllValues().get(0);
        LocalDateTime currentTo = to.getAllValues().get(0);
        LocalDateTime previousFrom = from.getAllValues().get(1);
        LocalDateTime previousTo = to.getAllValues().get(1);

        assertEquals(currentFrom, previousTo, "the previous window must end exactly where the current one begins");
        assertEquals(Duration.between(currentFrom, currentTo), Duration.between(previousFrom, previousTo));
    }

    @Test
    void theSeriesIsBuiltFromTheCurrentWindowOnly() {
        // Only the totals are fetched twice; the chart shows the current period.
        service.getPerformance(COMPANY_ID, BRANCH_ID, SALES_USER, "WEEK");

        verify(dbUserPerformance).getSeries(eq(COMPANY_ID), eq(BRANCH_ID), eq(SALES_USER),
                eq(LocalDate.now().minusDays(6).atStartOfDay()),
                eq(LocalDate.now().plusDays(1).atStartOfDay()),
                eq("day"));
    }

    // ---------------------------------------------------------------------
    // Percentage change
    // ---------------------------------------------------------------------

    @Test
    void growthFromNothingIsReportedAsOneHundredPercent() {
        // Mathematically undefined, so a convention is required. Worth knowing it is flat 100
        // regardless of magnitude: a first sale of 5 and a first sale of 50,000 both read +100%.
        stubTotals(totals(5_000, 12), totals(0, 0));

        UserPerformanceResponse response =
                service.getPerformance(COMPANY_ID, BRANCH_ID, SALES_USER, "WEEK");

        assertEquals(100.0, response.getSalesChangePct(), 0.0001);
        assertEquals(100.0, response.getOrdersChangePct(), 0.0001);
    }

    @Test
    void nothingBeforeAndNothingNowIsZeroPercentRatherThanOneHundred() {
        stubTotals(totals(0, 0), totals(0, 0));

        UserPerformanceResponse response =
                service.getPerformance(COMPANY_ID, BRANCH_ID, SALES_USER, "WEEK");

        assertEquals(0.0, response.getSalesChangePct(), 0.0001);
    }

    @Test
    void anOrdinaryChangeIsRoundedToOneDecimalPlace() {
        // 1000 -> 1234 is 23.4%. The Math.round(x * 1000) / 10.0 dance is what produces one
        // decimal rather than a float with a long tail in the JSON.
        stubTotals(totals(1_234, 0), totals(1_000, 0));

        assertEquals(23.4,
                service.getPerformance(COMPANY_ID, BRANCH_ID, SALES_USER, "WEEK").getSalesChangePct(), 0.0001);
    }

    @Test
    void aDeclineIsReportedAsANegativePercentage() {
        stubTotals(totals(750, 0), totals(1_000, 0));

        assertEquals(-25.0,
                service.getPerformance(COMPANY_ID, BRANCH_ID, SALES_USER, "WEEK").getSalesChangePct(), 0.0001);
    }

    @Test
    void aNegativePreviousTotalInvertsTheSignOfTheChange() {
        // Recorded, not endorsed. Sales totals can go negative when returns outweigh sales in a
        // period. Dividing by a negative previous flips the sign, so recovering from -100 to +100
        // is reported as -200% — a strong improvement shown as a collapse. Guarding on
        // `previousValue <= 0` rather than `== 0` would fold this into the same 100% convention
        // already used for zero.
        stubTotals(totals(100, 0), totals(-100, 0));

        assertEquals(-200.0,
                service.getPerformance(COMPANY_ID, BRANCH_ID, SALES_USER, "WEEK").getSalesChangePct(), 0.0001);
    }

    // ---------------------------------------------------------------------
    // Response envelope
    // ---------------------------------------------------------------------

    @Test
    void theResponseCarriesTheUserTotalsAndSeriesItWasBuiltFrom() {
        UserPerformanceResponse.PerformanceTotals current = totals(5_000, 12);
        UserPerformanceResponse.PerformanceTotals previous = totals(4_000, 10);
        stubTotals(current, previous);
        List<UserPerformanceResponse.PerformancePoint> series = List.of(new UserPerformanceResponse.PerformancePoint());
        when(dbUserPerformance.getSeries(anyInt(), anyInt(), anyString(), any(), any(), anyString()))
                .thenReturn(series);

        UserPerformanceResponse response =
                service.getPerformance(COMPANY_ID, BRANCH_ID, SALES_USER, "WEEK");

        assertEquals(SALES_USER, response.getUserName());
        assertEquals(current, response.getCurrent());
        assertEquals(previous, response.getPrevious());
        assertEquals(series, response.getSeries());
        assertTrue(response.getGeneratedAt().endsWith("Z"), "generatedAt should be a UTC instant");
    }

    @Test
    void theCurrencyIsHardcodedForEveryTenant() {
        // Recorded, not endorsed: EGP is a literal, not read from company or branch settings, so
        // a tenant trading in another currency is shown its figures under the wrong symbol. Same
        // shape as the hardcoded stockPolicy in the offline bootstrap payload.
        assertEquals("EGP",
                service.getPerformance(COMPANY_ID, BRANCH_ID, SALES_USER, "WEEK").getCurrency());
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private String label(String period) {
        return service.getPerformance(COMPANY_ID, BRANCH_ID, SALES_USER, period).getPeriodLabel();
    }

    /** Returns {from, to} of the first getTotals call, which is always the current window. */
    private LocalDateTime[] capturedCurrentWindow(String period) {
        Mockito.clearInvocations(dbUserPerformance);
        service.getPerformance(COMPANY_ID, BRANCH_ID, SALES_USER, period);

        ArgumentCaptor<LocalDateTime> from = ArgumentCaptor.forClass(LocalDateTime.class);
        ArgumentCaptor<LocalDateTime> to = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(dbUserPerformance, Mockito.atLeastOnce())
                .getTotals(anyInt(), anyInt(), anyString(), from.capture(), to.capture());
        return new LocalDateTime[]{from.getAllValues().get(0), to.getAllValues().get(0)};
    }

    private String capturedBucketUnit(String period) {
        Mockito.clearInvocations(dbUserPerformance);
        service.getPerformance(COMPANY_ID, BRANCH_ID, SALES_USER, period);

        ArgumentCaptor<String> bucket = ArgumentCaptor.forClass(String.class);
        verify(dbUserPerformance).getSeries(anyInt(), anyInt(), anyString(), any(), any(), bucket.capture());
        return bucket.getValue();
    }

    private void stubTotals(UserPerformanceResponse.PerformanceTotals current,
                            UserPerformanceResponse.PerformanceTotals previous) {
        when(dbUserPerformance.getTotals(anyInt(), anyInt(), anyString(), any(), any()))
                .thenReturn(current, previous);
    }

    private UserPerformanceResponse.PerformanceTotals totals(double salesTotal, int ordersCount) {
        UserPerformanceResponse.PerformanceTotals totals = new UserPerformanceResponse.PerformanceTotals();
        totals.setSalesTotal(salesTotal);
        totals.setOrdersCount(ordersCount);
        return totals;
    }
}
