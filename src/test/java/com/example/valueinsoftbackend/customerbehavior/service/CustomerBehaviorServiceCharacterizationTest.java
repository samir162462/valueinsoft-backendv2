package com.example.valueinsoftbackend.customerbehavior.service;

import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.ai.service.AiSecurityContext;
import com.example.valueinsoftbackend.customerbehavior.dto.CustomerBehaviorConfig;
import com.example.valueinsoftbackend.customerbehavior.dto.CustomerBehaviorFilter;
import com.example.valueinsoftbackend.customerbehavior.dto.CustomerBehaviorOverview;
import com.example.valueinsoftbackend.customerbehavior.dto.CustomerBehaviorPage;
import com.example.valueinsoftbackend.customerbehavior.dto.CustomerBehaviorProfile;
import com.example.valueinsoftbackend.customerbehavior.dto.CustomerBehaviorRow;
import com.example.valueinsoftbackend.customerbehavior.dto.CustomerSegment;
import com.example.valueinsoftbackend.customerbehavior.repository.CustomerBehaviorConfigRepository;
import com.example.valueinsoftbackend.customerbehavior.repository.CustomerBehaviorMetricRecord;
import com.example.valueinsoftbackend.customerbehavior.repository.CustomerBehaviorMetricPage;
import com.example.valueinsoftbackend.customerbehavior.repository.CustomerBehaviorRepository;
import com.example.valueinsoftbackend.customerbehavior.repository.CustomerBehaviorSearchCriteria;
import com.example.valueinsoftbackend.customerbehavior.security.CustomerBehaviorRequestContext;
import com.example.valueinsoftbackend.customerbehavior.security.CustomerBehaviorSecurityService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CustomerBehaviorServiceCharacterizationTest {

    private CustomerBehaviorRepository repository;
    private CustomerBehaviorSecurityService security;
    private CustomerBehaviorService service;
    private AiSecurityContext context;
    private CustomerBehaviorRequestContext requestContext;

    @BeforeEach
    void setUp() {
        repository = mock(CustomerBehaviorRepository.class);
        CustomerBehaviorConfigRepository configs = mock(CustomerBehaviorConfigRepository.class);
        security = mock(CustomerBehaviorSecurityService.class);
        context = new AiSecurityContext(7, 3, "owner", "OWNER", 11L, Set.of(11L, 12L));
        requestContext = new CustomerBehaviorRequestContext(context, List.of(11, 12));
        CustomerBehaviorConfig config = new CustomerBehaviorConfig(
                null, 30, 60, 90, 180, 3, 5, BigDecimal.valueOf(500),
                BigDecimal.valueOf(0.15), BigDecimal.valueOf(0.10),
                3, "EGP", "Africa/Cairo");
        when(configs.findCompanyConfig(7)).thenReturn(Optional.of(config));
        service = new CustomerBehaviorService(repository, configs,
                new CustomerBehaviorSegmentationService(), security,
                mock(CustomerBehaviorAuditService.class), mock(DbCompany.class));
    }

    @Test
    void defaultSpendSortAndOffsetPagingRemainStable() {
        CustomerBehaviorFilter firstFilter = filter(null, null, null, 0, 2, null, null);
        prepare(firstFilter);
        CustomerBehaviorPage<CustomerBehaviorRow> first = service.searchCustomers(context, firstFilter);

        assertEquals(List.of(1L, 2L), first.items().stream().map(CustomerBehaviorRow::customerId).toList());
        assertEquals(4, first.total());
        assertEquals(2, first.totalPages());
        verify(repository, never()).findCustomerMetrics(any());

        CustomerBehaviorFilter secondFilter = filter(null, null, null, 1, 2, null, null);
        prepare(secondFilter);
        CustomerBehaviorPage<CustomerBehaviorRow> second = service.searchCustomers(context, secondFilter);
        assertEquals(List.of(4L, 3L), second.items().stream().map(CustomerBehaviorRow::customerId).toList());
    }

    @Test
    void segmentFilterIncludesSecondaryFlagsBeforeSearchAndMinimumOrders() {
        CustomerBehaviorFilter filter = filter(
                CustomerSegment.ACTIVE, 1, "cable", 0, 10, "customerName", "asc");
        prepare(filter);

        CustomerBehaviorPage<CustomerBehaviorRow> page = service.searchCustomers(context, filter);

        assertEquals(List.of(4L), page.items().stream().map(CustomerBehaviorRow::customerId).toList());
        assertEquals(CustomerSegment.RETURN_RISK, page.items().getFirst().segment());
        assertTrue(page.items().getFirst().secondaryFlags().contains(CustomerSegment.ACTIVE));
        ArgumentCaptor<CustomerBehaviorSearchCriteria> criteria =
                ArgumentCaptor.forClass(CustomerBehaviorSearchCriteria.class);
        verify(repository).searchCustomerMetrics(any(), criteria.capture());
        assertEquals(CustomerSegment.ACTIVE, criteria.getValue().segment());
        assertEquals(1, criteria.getValue().minimumOrders());
        assertEquals("cable", criteria.getValue().search());
        assertEquals(CustomerBehaviorSearchCriteria.Sort.CUSTOMER_NAME, criteria.getValue().sort());
        assertTrue(criteria.getValue().ascending());
        verify(repository, never()).findCustomerMetrics(any());
    }

    @Test
    void searchNormalizesNegativePageAndCapsPageSizeBeforeRepositoryCall() {
        CustomerBehaviorFilter filter = filter(null, null, null, -5, 10_000,
                "averageOrderValue", "ASC");
        when(security.authorizeView(context, filter)).thenReturn(requestContext);
        when(repository.searchCustomerMetrics(any(), any())).thenReturn(
                new CustomerBehaviorMetricPage(List.of(), 0, 0, 100, 0));

        CustomerBehaviorPage<CustomerBehaviorRow> page = service.searchCustomers(context, filter);

        ArgumentCaptor<CustomerBehaviorSearchCriteria> criteria =
                ArgumentCaptor.forClass(CustomerBehaviorSearchCriteria.class);
        verify(repository).searchCustomerMetrics(any(), criteria.capture());
        assertEquals(0, criteria.getValue().page());
        assertEquals(100, criteria.getValue().pageSize());
        assertEquals(CustomerBehaviorSearchCriteria.Sort.AVERAGE_ORDER_VALUE,
                criteria.getValue().sort());
        assertTrue(criteria.getValue().ascending());
        assertEquals(100, page.pageSize());
        verify(repository, never()).findCustomerMetrics(any());
    }

    @Test
    void overviewTotalsAndPrimarySegmentSummariesRemainExact() {
        CustomerBehaviorFilter filter = filter(null, null, null, 0, 25, null, null);
        prepareOverview(filter);

        CustomerBehaviorOverview overview = service.getOverview(context, filter);

        assertEquals(4, overview.totalRegisteredCustomers());
        assertEquals(3, overview.purchasingCustomers());
        assertEquals(2, overview.activeCustomers());
        assertEquals(2, overview.repeatCustomers());
        assertEquals(new BigDecimal("0.6667"), overview.repeatPurchaseRate());
        assertEquals(BigDecimal.valueOf(1280), overview.netCustomerSpend());
        assertEquals(BigDecimal.valueOf(1400), overview.grossCustomerSpend());
        assertEquals(new BigDecimal("100.0000"), overview.discountTotal());
        assertEquals(new BigDecimal("20.0000"), overview.returnTotal());
        assertEquals(new BigDecimal("160.0000"), overview.averageOrderValue());
        assertEquals(new BigDecimal("1.8750"), overview.averageBasketSize());
        assertEquals(1, overview.atRiskCustomerCount());
        assertEquals(1, overview.segments().stream()
                .filter(summary -> summary.segment() == CustomerSegment.VIP)
                .findFirst().orElseThrow().customerCount());
        assertEquals(1, overview.segments().stream()
                .filter(summary -> summary.segment() == CustomerSegment.RETURN_RISK)
                .findFirst().orElseThrow().customerCount());
        verify(repository, never()).findCustomerMetrics(any());
    }

    @Test
    void profileUsesOneCustomerMetricWithoutMaterializingTheTenant() {
        CustomerBehaviorFilter filter = filter(null, null, null, 0, 1, null, null);
        when(security.authorizeView(context, filter)).thenReturn(requestContext);
        when(repository.findCustomerMetric(any(), eq(2L))).thenReturn(Optional.of(metrics().get(1)));
        when(repository.findRecentOrders(any(), eq(2L), anyInt())).thenReturn(List.of());
        when(repository.findCustomerTopProducts(any(), eq(2L), anyInt())).thenReturn(List.of());
        when(repository.findCustomerTopCategories(any(), eq(2L), anyInt())).thenReturn(List.of());
        when(repository.findSpendTrend(any(), eq(2L))).thenReturn(List.of());

        CustomerBehaviorProfile profile = service.getCustomerProfile(context, 2, filter);

        assertEquals(2, profile.summary().customerId());
        assertEquals(CustomerSegment.AT_RISK, profile.summary().segment());
        verify(repository).findCustomerMetric(any(), eq(2L));
        verify(repository, never()).findCustomerMetrics(any());
    }

    private CustomerBehaviorFilter filter(CustomerSegment segment, Integer minOrders,
                                          String search, int page, int pageSize,
                                          String sortBy, String direction) {
        return new CustomerBehaviorFilter(List.of(11, 12),
                LocalDate.of(2026, 5, 1), LocalDate.of(2026, 8, 19),
                segment, minOrders, search, page, pageSize, sortBy, direction);
    }

    private void prepare(CustomerBehaviorFilter filter) {
        when(security.authorizeView(context, filter)).thenReturn(requestContext);
        List<CustomerBehaviorMetricRecord> source;
        long total;
        int totalPages;
        if (filter.segment() == CustomerSegment.ACTIVE) {
            source = List.of(metrics().get(3));
            total = 1;
            totalPages = 1;
        } else if (filter.page() == 1) {
            source = List.of(metrics().get(3), metrics().get(2));
            total = 4;
            totalPages = 2;
        } else {
            source = List.of(metrics().get(0), metrics().get(1));
            total = 4;
            totalPages = 2;
        }
        when(repository.searchCustomerMetrics(any(), any())).thenReturn(
                new CustomerBehaviorMetricPage(
                        source, total, filter.page(), filter.pageSize(), totalPages));
    }

    private void prepareOverview(CustomerBehaviorFilter filter) {
        when(security.authorizeView(context, filter)).thenReturn(requestContext);
        doAnswer(invocation -> {
            Consumer<CustomerBehaviorMetricRecord> consumer = invocation.getArgument(1);
            metrics().forEach(consumer);
            return null;
        }).when(repository).streamCustomerMetrics(any(), any());
    }

    private List<CustomerBehaviorMetricRecord> metrics() {
        return List.of(
                metric(1, "Alpha", 11, 5, 6, 1000, 100, 0, 10,
                        LocalDate.of(2026, 8, 10), "Phone", "Mobiles", 800, 900,
                        LocalDate.of(2025, 1, 1)),
                metric(2, "Beta", 12, 2, 3, 300, 0, 0, 4,
                        LocalDate.of(2026, 5, 11), "Case", "Accessories", 200, 300,
                        LocalDate.of(2025, 2, 1)),
                metric(3, "Gamma", 11, 0, 0, 0, 0, 0, 0,
                        null, null, null, 0, 0,
                        LocalDate.of(2026, 8, 10)),
                metric(4, "Delta", 12, 1, 1, 100, 0, 20, 1,
                        LocalDate.of(2026, 8, 18), "Cable", "Accessories", 80, 80,
                        LocalDate.of(2025, 3, 1)));
    }

    private CustomerBehaviorMetricRecord metric(long id, String name, int branch,
                                                 long orders, long historicalOrders,
                                                 int gross, int discount, int returned, int quantity,
                                                 LocalDate lastPurchase, String product, String category,
                                                 int favoriteCategorySpend, int totalCategorySpend,
                                                 LocalDate registered) {
        LocalDateTime last = lastPurchase == null ? null : lastPurchase.atStartOfDay();
        LocalDateTime first = historicalOrders == 0 ? null : last.minusDays(historicalOrders * 10);
        return new CustomerBehaviorMetricRecord(
                id, name, "0100000000" + id, branch, "Branch " + branch,
                registered.atStartOfDay(), orders, historicalOrders,
                BigDecimal.valueOf(gross), BigDecimal.valueOf(discount),
                BigDecimal.valueOf(returned), BigDecimal.valueOf(gross - discount - returned),
                BigDecimal.valueOf(quantity), first, last, product, category,
                BigDecimal.valueOf(favoriteCategorySpend), BigDecimal.valueOf(totalCategorySpend));
    }
}
