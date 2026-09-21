package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.DatabaseRequests.DbBranchSettings;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosOrder;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosShiftPeriod;
import com.example.valueinsoftbackend.Model.Order;
import com.example.valueinsoftbackend.Model.Request.CreateOrderRequest;
import com.example.valueinsoftbackend.Model.Request.OrderItemRequest;
import com.example.valueinsoftbackend.Model.Response.CreateOrderResult;
import com.example.valueinsoftbackend.Service.finance.FinanceOperationalPostingService;
import com.example.valueinsoftbackend.loyalty.service.LoyaltyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * `OrderService.createOrder` delegates to `PosSalePostingService`, so almost all of its own
 * behaviour lives in `toOrder` — the mapping from the wire request onto the `Order` the rest
 * of the system posts.
 *
 * That mapping is exactly the kind of code that fails silently. A dropped field does not
 * throw; it just means a value the caller supplied never reaches the database. This class
 * pins every field that is set there, because the only way that bug becomes visible is a
 * test that looks.
 */
class OrderServiceTest {

    private static final int COMPANY_ID = 11;
    private static final int BRANCH_ID = 7;

    private DbPosOrder dbPosOrder;
    private DbPosShiftPeriod dbPosShiftPeriod;
    private FinanceOperationalPostingService financeOperationalPostingService;
    private PosSalePostingService posSalePostingService;
    private DbBranchSettings dbBranchSettings;
    private LoyaltyService loyaltyService;
    private OrderService service;

    @BeforeEach
    void setUp() {
        dbPosOrder = mock(DbPosOrder.class);
        dbPosShiftPeriod = mock(DbPosShiftPeriod.class);
        financeOperationalPostingService = mock(FinanceOperationalPostingService.class);
        posSalePostingService = mock(PosSalePostingService.class);
        dbBranchSettings = mock(DbBranchSettings.class);
        loyaltyService = mock(LoyaltyService.class);
        service = new OrderService(dbPosOrder, dbPosShiftPeriod, financeOperationalPostingService,
                posSalePostingService, dbBranchSettings, loyaltyService);

        when(posSalePostingService.postSale(anyInt(), any())).thenReturn(result());
    }

    /** The Order handed to the posting service — where every mapping assertion is made. */
    private Order postedOrder() {
        ArgumentCaptor<Order> captor = ArgumentCaptor.forClass(Order.class);
        verify(posSalePostingService).postSale(anyInt(), captor.capture());
        return captor.getValue();
    }

    @Test
    void delegatesToThePostingServiceAndReturnsItsResult() {
        CreateOrderResult expected = result();
        when(posSalePostingService.postSale(anyInt(), any())).thenReturn(expected);

        CreateOrderResult actual = service.createOrder(request().build(), COMPANY_ID);

        assertSame(expected, actual);
        verify(posSalePostingService).postSale(anyInt(), any());
    }

    @Test
    void rejectsANonPositiveCompanyId() {
        assertThrows(RuntimeException.class, () -> service.createOrder(request().build(), 0));
        verify(posSalePostingService, org.mockito.Mockito.never()).postSale(anyInt(), any());
    }

    // ── Regression: the idempotency key used to be dropped ────────────────────────────

    @Test
    void carriesTheIdempotencyKeyOntoTheOrder() {
        service.createOrder(request().idempotencyKey("idem-abc-123").build(), COMPANY_ID);

        // `DbPosOrder.addOrder` guards its whole dedup branch on this being non-null. While
        // `toOrder` omitted the setter, every retry inserted a second order and
        // `idempotencyHit` was never true — the POS client's replay safety was doing nothing.
        assertEquals("idem-abc-123", postedOrder().getIdempotencyKey());
    }

    @Test
    void leavesTheIdempotencyKeyNullWhenTheCallerSuppliesNone() {
        service.createOrder(request().idempotencyKey(null).build(), COMPANY_ID);

        // Null is the documented "no dedup requested" signal; it must not become "".
        assertNull(postedOrder().getIdempotencyKey());
    }

    // ── Mapping ───────────────────────────────────────────────────────────────────────

    @Test
    void carriesTheExpectedShiftOntoTheOrder() {
        service.createOrder(request().expectedShiftId(42).build(), COMPANY_ID);

        // Replayed offline sales assert the shift they were rung up in; the posting service
        // rejects a mismatch. If this were dropped the check would silently never fire.
        assertEquals(Integer.valueOf(42), postedOrder().getExpectedShiftId());
    }

    @Test
    void carriesTheReceivableFieldsOntoTheOrder() {
        service.createOrder(request()
                .receivablePartyType("SUPPLIER")
                .receivableSupplierId(314)
                .paidNowAmount(new BigDecimal("25.00"))
                .build(), COMPANY_ID);

        Order order = postedOrder();
        assertEquals("SUPPLIER", order.getReceivablePartyType());
        assertEquals(Integer.valueOf(314), order.getReceivableSupplierId());
        assertEquals(new BigDecimal("25.00"), order.getPaidNowAmount());
    }

    @Test
    void defaultsNullLoyaltyCountsToZeroRatherThanFailing() {
        service.createOrder(request().build(), COMPANY_ID);

        Order order = postedOrder();
        assertEquals(0, order.getLoyaltyPointsRedeemed());
        assertEquals(0, order.getLoyaltyPointsEarned());
    }

    @Test
    void trimsTheTextFieldsItCopies() {
        service.createOrder(request()
                .clientName("  Walk-in  ")
                .salesUser("  cashier.one  ")
                .build(), COMPANY_ID);

        Order order = postedOrder();
        assertEquals("Walk-in", order.getClientName());
        assertEquals("cashier.one", order.getSalesUser());
    }

    @Test
    void substitutesAnEmptyClientNameForNull() {
        service.createOrder(request().clientName(null).build(), COMPANY_ID);
        assertEquals("", postedOrder().getClientName());
    }

    @Test
    void promotesALegacySerialIntoTheUnitIdentifiers() {
        service.createOrder(request()
                .item(new OrderItemRequest(1, "Phone", 1, 100, 100, 1, List.of(), List.of(), "  IMEI-9  "))
                .build(), COMPANY_ID);

        // Older clients send the identifier in `serial`. It only fills in when the modern
        // list is empty, so a client sending both does not get a duplicate.
        assertEquals(List.of("IMEI-9"), postedOrder().getOrderDetails().get(0).getUnitIdentifiers());
    }

    @Test
    void leavesSuppliedUnitIdentifiersAlone() {
        service.createOrder(request()
                .item(new OrderItemRequest(1, "Phone", 1, 100, 100, 1, List.of(), List.of("IMEI-1"), "IMEI-OTHER"))
                .build(), COMPANY_ID);

        assertEquals(List.of("IMEI-1"), postedOrder().getOrderDetails().get(0).getUnitIdentifiers());
    }

    @Test
    void ignoresABlankSerial() {
        service.createOrder(request()
                .item(new OrderItemRequest(1, "Phone", 1, 100, 100, 1, List.of(), List.of(), "   "))
                .build(), COMPANY_ID);

        assertEquals(List.of(), postedOrder().getOrderDetails().get(0).getUnitIdentifiers());
    }

    // ── Fixture ───────────────────────────────────────────────────────────────────────

    private CreateOrderResult result() {
        return new CreateOrderResult(501, "R-501", false, 42,
                Timestamp.valueOf("2026-08-28 10:00:00"));
    }

    private Builder request() {
        return new Builder();
    }

    /**
     * `CreateOrderRequest` has 21 positional components, so a literal constructor call per
     * test would bury the one field each test is actually about.
     */
    private static final class Builder {
        private String clientName = "Walk-in";
        private String salesUser = "cashier.one";
        private String receivablePartyType = "CLIENT";
        private Integer receivableSupplierId = 0;
        private BigDecimal paidNowAmount = new BigDecimal("100.00");
        private String idempotencyKey = "idem-default";
        private Integer expectedShiftId = null;
        private OrderItemRequest item =
                new OrderItemRequest(1, "Item", 1, 100, 100, 1, List.of(), List.of(), "");

        Builder clientName(String value) { this.clientName = value; return this; }
        Builder salesUser(String value) { this.salesUser = value; return this; }
        Builder receivablePartyType(String value) { this.receivablePartyType = value; return this; }
        Builder receivableSupplierId(Integer value) { this.receivableSupplierId = value; return this; }
        Builder paidNowAmount(BigDecimal value) { this.paidNowAmount = value; return this; }
        Builder idempotencyKey(String value) { this.idempotencyKey = value; return this; }
        Builder expectedShiftId(Integer value) { this.expectedShiftId = value; return this; }
        Builder item(OrderItemRequest value) { this.item = value; return this; }

        CreateOrderRequest build() {
            return new CreateOrderRequest(
                    0, null, clientName, "Dirict", 0, 100, salesUser, BRANCH_ID, 0, 100,
                    List.of(item), null, null, null, null, null,
                    receivablePartyType, receivableSupplierId, paidNowAmount,
                    idempotencyKey, expectedShiftId);
        }
    }
}
