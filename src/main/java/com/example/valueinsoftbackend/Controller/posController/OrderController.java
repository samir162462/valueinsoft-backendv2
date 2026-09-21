package com.example.valueinsoftbackend.Controller.posController;

import com.example.valueinsoftbackend.Config.EndpointOwnership;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosOrder;
import com.example.valueinsoftbackend.Model.Order;
import com.example.valueinsoftbackend.Model.OrderDetails;
import com.example.valueinsoftbackend.Model.Request.BounceBackOrderRequest;
import com.example.valueinsoftbackend.Model.Request.CreateOrderRequest;
import com.example.valueinsoftbackend.Model.Request.OrderPeriodRequest;
import com.example.valueinsoftbackend.Model.Response.CreateOrderResult;
import com.example.valueinsoftbackend.Model.Response.OrderHeaderPageResponse;
import com.example.valueinsoftbackend.Service.OrderHistoryService;
import com.example.valueinsoftbackend.Service.finance.PaymentTypeClassifier;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.Service.security.TenantScopeGuard;
import com.example.valueinsoftbackend.Service.OrderService;
import com.example.valueinsoftbackend.notification.producer.NotificationPilotIntegrationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.format.annotation.DateTimeFormat;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.security.Principal;
import java.time.LocalDateTime;
import java.util.ArrayList;

@RestController
@Validated
@RequestMapping("/Order")
public class OrderController {

    private final DbPosOrder dbPosOrder;
    private final OrderService orderService;
    private final OrderHistoryService orderHistoryService;
    private final AuthorizationService authorizationService;
    private final TenantScopeGuard tenantScopeGuard;
    private NotificationPilotIntegrationService notificationPilotIntegrationService;

    @Autowired
    public OrderController(DbPosOrder dbPosOrder,
                           OrderService orderService,
                           OrderHistoryService orderHistoryService,
                           AuthorizationService authorizationService,
                           TenantScopeGuard tenantScopeGuard) {
        this.dbPosOrder = dbPosOrder;
        this.orderService = orderService;
        this.orderHistoryService = orderHistoryService;
        this.authorizationService = authorizationService;
        this.tenantScopeGuard = tenantScopeGuard;
    }

    @Autowired(required = false)
    void setNotificationPilotIntegrationService(
            NotificationPilotIntegrationService notificationPilotIntegrationService) {
        this.notificationPilotIntegrationService = notificationPilotIntegrationService;
    }

    @PostMapping("/{companyId}/saveOrder")
    @Deprecated
    @EndpointOwnership(consumer = EndpointOwnership.Consumer.INTERNAL, owner = "legacy-pos-order-create", capability = "pos.sale.create", dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH, lifecycle = EndpointOwnership.Lifecycle.DEPRECATED)
    ResponseEntity<Integer> newOrder(@Valid @RequestBody CreateOrderRequest newOrderShiftIn,
                                     @PathVariable @Positive int companyId,
                                     Principal principal) {
        TenantScopeGuard.ResolvedTenantScope scope =
                tenantScopeGuard.requireScope(principal.getName(), companyId, newOrderShiftIn.branchId());
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                scope.companyId(),
                newOrderShiftIn.branchId(),
                "pos.sale.create"
        );
        CreateOrderResult result = orderService.createOrder(newOrderShiftIn, scope.companyId());
        notifyPosPayment(scope.companyId(), newOrderShiftIn, result, principal.getName());
        return ResponseEntity.status(201).body(result.orderId());
    }

    @PostMapping("/v2/pos/{companyId}/orders")
    ResponseEntity<com.example.valueinsoftbackend.Model.Response.CreateOrderResult> newOrderV2(
            @Valid @RequestBody CreateOrderRequest newOrderShiftIn,
            @PathVariable @Positive int companyId,
            Principal principal) {
        TenantScopeGuard.ResolvedTenantScope scope =
                tenantScopeGuard.requireScope(principal.getName(), companyId, newOrderShiftIn.branchId());
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                scope.companyId(),
                newOrderShiftIn.branchId(),
                "pos.sale.create"
        );
        CreateOrderResult result = orderService.createOrder(newOrderShiftIn, scope.companyId());
        notifyPosPayment(scope.companyId(), newOrderShiftIn, result, principal.getName());
        return ResponseEntity.status(result.idempotencyHit() ? 200 : 201).body(result);
    }

    @GetMapping("/v2/pos/{companyId}/orders")
    public OrderHeaderPageResponse orderHeadersByPeriod(
            @PathVariable @Positive int companyId,
            @RequestParam @Positive int branchId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(required = false) @Positive Integer cursor,
            @RequestParam(defaultValue = "50") @Min(1) @Max(200) Integer size,
            Principal principal) {
        TenantScopeGuard.ResolvedTenantScope scope =
                requireOrderReadScope(companyId, branchId, principal);
        return orderHistoryService.byPeriod(
                scope.companyId(), branchId, from, to, cursor, size);
    }

    @GetMapping("/v2/pos/{companyId}/clients/{clientId}/orders")
    public OrderHeaderPageResponse orderHeadersByClient(
            @PathVariable @Positive int companyId,
            @PathVariable @Positive int clientId,
            @RequestParam @Positive int branchId,
            @RequestParam(required = false) @Positive Integer cursor,
            @RequestParam(defaultValue = "50") @Min(1) @Max(200) Integer size,
            Principal principal) {
        TenantScopeGuard.ResolvedTenantScope scope =
                requireOrderReadScope(companyId, branchId, principal);
        return orderHistoryService.byClient(
                scope.companyId(), branchId, clientId, cursor, size);
    }

    @GetMapping("/v2/pos/{companyId}/shifts/{shiftId}/orders")
    public OrderHeaderPageResponse orderHeadersByShift(
            @PathVariable @Positive int companyId,
            @PathVariable @Positive int shiftId,
            @RequestParam @Positive int branchId,
            @RequestParam(required = false) @Positive Integer cursor,
            @RequestParam(defaultValue = "50") @Min(1) @Max(200) Integer size,
            Principal principal) {
        TenantScopeGuard.ResolvedTenantScope scope =
                requireOrderReadScope(companyId, branchId, principal);
        return orderHistoryService.byShift(
                scope.companyId(), branchId, shiftId, cursor, size);
    }

    private TenantScopeGuard.ResolvedTenantScope requireOrderReadScope(
            int companyId,
            int branchId,
            Principal principal) {
        TenantScopeGuard.ResolvedTenantScope scope =
                tenantScopeGuard.requireScope(principal.getName(), companyId, branchId);
        authorizationService.assertAuthenticatedCapability(
                principal.getName(), scope.companyId(), branchId, "pos.sale.read");
        return scope;
    }

    private void notifyPosPayment(int companyId,
                                  CreateOrderRequest request,
                                  CreateOrderResult result,
                                  String actorName) {
        if (notificationPilotIntegrationService == null || result.idempotencyHit()) {
            return;
        }
        boolean receivable = PaymentTypeClassifier.classify(request.orderType()).category()
                == PaymentTypeClassifier.Category.RECEIVABLE;
        BigDecimal amount = receivable
                ? request.paidNowAmount()
                : BigDecimal.valueOf(request.orderTotal());
        if (amount == null || amount.signum() <= 0) {
            return;
        }
        notificationPilotIntegrationService.afterPosPaymentReceived(
                companyId,
                request.branchId(),
                result.orderId(),
                result.receiptNumber(),
                amount,
                receivable ? "PARTIAL" : "FULL",
                actorName);
    }

    @PostMapping(path = {"/getOrders", "/{companyId}/getOrders"})
    @Deprecated
    @EndpointOwnership(consumer = EndpointOwnership.Consumer.INTERNAL, owner = "legacy-pos-order-history", capability = "pos.sale.read", dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH, lifecycle = EndpointOwnership.Lifecycle.DEPRECATED)
    public ArrayList<Order> getProducts(
            @Valid @RequestBody OrderPeriodRequest data,
            @PathVariable(value = "companyId", required = false) Integer pathCompanyId,
            @RequestParam(value = "companyId", required = false) Integer queryCompanyId,
            Principal principal
    ) {
        Integer requestedCompanyId = pathCompanyId != null ? pathCompanyId : queryCompanyId;
        TenantScopeGuard.ResolvedTenantScope scope =
                tenantScopeGuard.requireScope(principal.getName(), requestedCompanyId, data.branchId());
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                scope.companyId(),
                data.branchId(),
                "pos.sale.read"
        );
        return orderService.getOrdersByPeriod(data, scope.companyId());
    }

    @RequestMapping(path = "/getOrdersByClientId/{companyId}/{branchId}/{clientId}", method = RequestMethod.GET)
    @Deprecated
    @EndpointOwnership(consumer = EndpointOwnership.Consumer.INTERNAL, owner = "legacy-pos-client-order-history", capability = "pos.sale.read", dataScope = EndpointOwnership.DataScope.COMPANY_BRANCH, lifecycle = EndpointOwnership.Lifecycle.DEPRECATED)
    public ResponseEntity<ArrayList<Order>> getOrdersByClientId(@PathVariable @Positive int clientId,
                                                                @PathVariable @Positive int branchId,
                                                                @PathVariable @Positive int companyId,
                                                                Principal principal) {
        TenantScopeGuard.ResolvedTenantScope scope =
                tenantScopeGuard.requireScope(principal.getName(), companyId, branchId);
        authorizationService.assertAuthenticatedCapability(principal.getName(), scope.companyId(), branchId, "pos.sale.read");
        ArrayList<Order> orders = dbPosOrder.getOrdersByClientId(clientId, branchId, scope.companyId());
        String successor = "/Order/v2/pos/" + scope.companyId() + "/clients/" + clientId
                + "/orders?branchId=" + branchId;
        return ResponseEntity.ok()
                .header("Deprecation", "true")
                .header("Sunset", "Wed, 30 Sep 2026 23:59:59 GMT")
                .header("Link", "<" + successor + ">; rel=\"successor-version\"")
                .body(orders);
    }

    @GetMapping("/{companyId}/search/{branchId}")
    public ResponseEntity<Order> searchOrderByReceipt(
            @PathVariable @Positive int companyId,
            @PathVariable @Positive int branchId,
            @RequestParam("q") String receiptNumber,
            Principal principal) {
        TenantScopeGuard.ResolvedTenantScope scope =
                tenantScopeGuard.requireScope(principal.getName(), companyId, branchId);
        authorizationService.assertAuthenticatedCapability(principal.getName(), scope.companyId(), branchId, "pos.sale.read");
        Order order = dbPosOrder.getOrderByReceiptNumber(scope.companyId(), branchId, receiptNumber);
        if (order == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(order);
    }

    @RequestMapping(path = "/getOrdersDetailsByOrderId/{companyId}/{branchId}/{orderId}", method = RequestMethod.GET)
    public ArrayList<OrderDetails> ordersDetailsByOrderId(@PathVariable @Positive int orderId,
                                                          @PathVariable @Positive int branchId,
                                                          @PathVariable @Positive int companyId,
                                                          Principal principal) {
        TenantScopeGuard.ResolvedTenantScope scope =
                tenantScopeGuard.requireScope(principal.getName(), companyId, branchId);
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                scope.companyId(),
                branchId,
                "pos.sale.read"
        );
        return dbPosOrder.getOrdersDetailsByOrderId(orderId, branchId, scope.companyId());
    }

    @RequestMapping(value = "/{companyId}/bounceBackProduct", method = RequestMethod.POST)
    String bounceBackProduct(@Valid @RequestBody BounceBackOrderRequest data,
                             @PathVariable @Positive int companyId,
                             Principal principal) {
        TenantScopeGuard.ResolvedTenantScope scope =
                tenantScopeGuard.requireScope(principal.getName(), companyId, data.getBranchId());
        authorizationService.assertAuthenticatedCapability(
                principal.getName(),
                scope.companyId(),
                data.getBranchId(),
                "pos.sale.edit"
        );
        return orderService.bounceBackProduct(data, scope.companyId());
    }
}
