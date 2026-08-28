package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.Model.Request.*;
import com.example.valueinsoftbackend.Service.client.ClientReceiptService;
import com.example.valueinsoftbackend.Service.finance.FinanceOperationalPostingService;
import lombok.extern.slf4j.Slf4j;

import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosOrder;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosShiftPeriod;
import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.ShiftOrderAggregate;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Order;
import com.example.valueinsoftbackend.Model.Response.ShiftBranchSummaryResponse;
import com.example.valueinsoftbackend.Model.Response.ShiftPageResponse;
import com.example.valueinsoftbackend.Model.Shift.Shift;
import com.example.valueinsoftbackend.Model.Shift.ShiftPeriod;
import com.example.valueinsoftbackend.notification.producer.NotificationPilotIntegrationService;
import com.example.valueinsoftbackend.util.TenantSqlIdentifiers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
@Slf4j
public class ShiftService {

    private static final int DEFAULT_SHIFT_PAGE_SIZE = 50;
    private static final int MAX_SHIFT_PAGE_SIZE = 200;
    private static final Set<String> ALLOWED_MOVEMENT_TYPES =
            Set.of("PAID_IN", "PAID_OUT", "SAFE_DROP", "CASH_ADJUSTMENT");

    private final DbPosShiftPeriod dbPosShiftPeriod;
    private final DbPosOrder dbPosOrder;
    private final ClientReceiptService clientReceiptService;
    private final FinanceOperationalPostingService financeOperationalPostingService;
    private NotificationPilotIntegrationService notificationPilotIntegrationService;

    public ShiftService(DbPosShiftPeriod dbPosShiftPeriod, 
                        DbPosOrder dbPosOrder,
                        ClientReceiptService clientReceiptService,
                        FinanceOperationalPostingService financeOperationalPostingService) {
        this.dbPosShiftPeriod = dbPosShiftPeriod;
        this.dbPosOrder = dbPosOrder;
        this.clientReceiptService = clientReceiptService;
        this.financeOperationalPostingService = financeOperationalPostingService;
    }

    @Autowired(required = false)
    void setNotificationPilotIntegrationService(
            NotificationPilotIntegrationService notificationPilotIntegrationService) {
        this.notificationPilotIntegrationService = notificationPilotIntegrationService;
    }

    // ── lifecycle ───────────────────────────────────────

    /**
     * Opens a new shift with opening float, cashier tracking, and audit logging.
     */
    @Transactional
    public Shift openShift(int companyId, OpenShiftRequest request, String principalName) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        TenantSqlIdentifiers.requirePositive(request.branchId(), "branchId");

        Shift existing = dbPosShiftPeriod.getActiveShift(companyId, request.branchId());
        if (existing != null) {
            return existing;
        }

        BigDecimal openingFloat = BigDecimal.valueOf(request.openingFloat());
        Timestamp now = new Timestamp(System.currentTimeMillis());

        Shift shift = dbPosShiftPeriod.insertShift(
                companyId,
                request.branchId(),
                now,
                principalName,
                openingFloat,
                request.registerCode()
        );

        dbPosShiftPeriod.insertCashMovement(
                companyId, shift.getShiftId(), shift.getBranchId(),
                "OPENING_FLOAT", openingFloat, principalName,
                "Opening float set at shift start", null, null, null, null
        );

        dbPosShiftPeriod.insertShiftEvent(
                companyId, shift.getShiftId(), shift.getBranchId(),
                "SHIFT_OPENED", principalName, null, null,
                "{\"openingFloat\":" + openingFloat + "}"
        );
        if (notificationPilotIntegrationService != null) {
            notificationPilotIntegrationService.afterShiftOpened(
                    companyId, shift.getBranchId(), shift.getShiftId(), principalName);
        }

        log.info("Opened shift {} for company {} branch {} by {}",
                shift.getShiftId(), companyId, request.branchId(), principalName);
        return shift;
    }

    public Shift getActiveShift(int companyId, int branchId) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        Shift shift = dbPosShiftPeriod.getActiveShift(companyId, branchId);
        if (shift != null) {
            enrichShiftSummary(companyId, shift);
        }
        return shift;
    }

    public Shift getShiftById(int companyId, int shiftId) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        Shift shift = dbPosShiftPeriod.getShiftById(companyId, shiftId);
        if (shift != null) {
            enrichShiftSummary(companyId, shift);
        }
        return shift;
    }

    public ArrayList<Shift> getBranchShifts(int companyId, int branchId) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        return dbPosShiftPeriod.getBranchShifts(companyId, branchId);
    }

    public ShiftPageResponse getBranchShiftsPage(int companyId,
                                                 int branchId,
                                                 Integer beforeShiftId,
                                                 Integer requestedSize) {
        return getBranchShiftsPage(companyId, branchId, beforeShiftId, requestedSize, null);
    }

    public ShiftPageResponse getBranchShiftsPage(int companyId,
                                                 int branchId,
                                                 Integer beforeShiftId,
                                                 Integer requestedSize,
                                                 Integer shiftId) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        TenantSqlIdentifiers.requirePositive(branchId, "branchId");
        int pageSize = requestedSize == null
                ? DEFAULT_SHIFT_PAGE_SIZE
                : Math.max(1, Math.min(requestedSize, MAX_SHIFT_PAGE_SIZE));
        if (shiftId != null) {
            TenantSqlIdentifiers.requirePositive(shiftId, "shiftId");
            List<Shift> item = dbPosShiftPeriod.findBranchShiftById(
                    companyId, branchId, shiftId);
            return new ShiftPageResponse(List.copyOf(item), null, false, 1, null);
        }
        List<Shift> rows = dbPosShiftPeriod.findBranchShiftsPage(
                companyId, branchId, beforeShiftId, pageSize + 1);
        boolean hasMore = rows.size() > pageSize;
        List<Shift> items = List.copyOf(rows.subList(0, Math.min(pageSize, rows.size())));
        Integer nextBeforeShiftId = hasMore && !items.isEmpty()
                ? items.getLast().getShiftId()
                : null;
        ShiftBranchSummaryResponse summary = beforeShiftId == null
                ? dbPosShiftPeriod.summarizeBranchShifts(companyId, branchId)
                : null;
        return new ShiftPageResponse(items, nextBeforeShiftId, hasMore, pageSize, summary);
    }

    public List<Map<String, Object>> getShiftEvents(int companyId, int shiftId) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        return dbPosShiftPeriod.getShiftEvents(companyId, shiftId);
    }

    public Map<String, Object> getReconciliation(int companyId, int shiftId) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");

        BigDecimal expectedCash = dbPosShiftPeriod.computeExpectedCash(companyId, shiftId);
        List<Map<String, Object>> movements = dbPosShiftPeriod.getCashMovements(companyId, shiftId);

        Map<String, Object> result = new HashMap<>();
        result.put("expectedCash", expectedCash);
        result.put("cashMovements", movements);
        return result;
    }

    /**
     * Records a manual cash movement (PAID_IN, PAID_OUT, SAFE_DROP) during a shift.
     * Links to ClientReceipt if clientId is present.
     */
    @Transactional
    public Map<String, Object> recordCashMovement(int companyId, int shiftId,
                                                  CashMovementRequest request,
                                                  String principalName) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");
        String type = request.movementType();
        if (!ALLOWED_MOVEMENT_TYPES.contains(type)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_MOVEMENT_TYPE",
                    "Allowed types: " + ALLOWED_MOVEMENT_TYPES);
        }

        Shift shift = dbPosShiftPeriod.getShiftById(companyId, shiftId);
        if (!"OPEN".equals(shift.getStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "SHIFT_NOT_OPEN", "Shift is not active");
        }

        BigDecimal amount = BigDecimal.valueOf(request.amount());
        Long cashMovementId = dbPosShiftPeriod.insertCashMovement(
                companyId, shiftId, shift.getBranchId(),
                type, amount, principalName, request.note(),
                (request.clientId() != null && request.clientId() > 0) ? request.clientId() : null,
                request.associatedUserId(), request.referenceType(), request.referenceId()
        );

        if ("SAFE_DROP".equals(type)) {
            enqueueFinanceSafeDropAfterCommit(
                    companyId,
                    shift.getBranchId(),
                    shiftId,
                    cashMovementId,
                    amount,
                    new Timestamp(System.currentTimeMillis()),
                    principalName
            );
        }

        // Link to Client Receipt if clientId is present (Sync accounts)
        if (request.clientId() != null && request.clientId() > 0) {
            String receiptType = null;
            if ("PAID_IN".equals(type)) receiptType = "Payment";
            else if ("PAID_OUT".equals(type)) receiptType = "Refund";

            if (receiptType != null) {
                CreateClientReceiptRequest receiptReq = new CreateClientReceiptRequest();
                receiptReq.setClientId(request.clientId());
                receiptReq.setBranchId(shift.getBranchId());
                receiptReq.setAmount(amount);
                receiptReq.setType(receiptType);
                receiptReq.setUserName(principalName);
                clientReceiptService.addClientReceipt(companyId, receiptReq);
            }
        }

        dbPosShiftPeriod.insertShiftEvent(
                companyId, shiftId, shift.getBranchId(),
                "CASH_MOVEMENT", principalName, null, type,
                "{\"amount\":" + amount + ",\"type\":\"" + type + "\"}"
        );

        Map<String, Object> result = new HashMap<>();
        result.put("shiftId", shiftId);
        result.put("movementType", type);
        result.put("amount", amount);
        return result;
    }

    /**
     * Closes a shift with server-side cash reconciliation and balance validation.
     */
    @Transactional
    public Shift closeShiftWithReconciliation(int companyId, int shiftId,
                                               CloseShiftRequest request,
                                               String principalName) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");

        Shift shift = dbPosShiftPeriod.getShiftForUpdate(companyId, shiftId);
        if (!"OPEN".equals(shift.getStatus()) && !"CLOSING".equals(shift.getStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "SHIFT_NOT_CLOSABLE",
                    "Shift is in status " + shift.getStatus() + " and cannot be closed");
        }

        BigDecimal expectedCash = dbPosShiftPeriod.computeExpectedCash(companyId, shiftId);
        BigDecimal countedCash = BigDecimal.valueOf(request.countedCash());
        BigDecimal variance = countedCash.subtract(expectedCash);

        ShiftOrderAggregate orderSummary = dbPosOrder.summarizeShiftOrders(
                companyId, shift.getBranchId(), shiftId);
        int orderCount = orderSummary.orderCount();
        BigDecimal grossSales = orderSummary.grossSales();
        BigDecimal netSales = orderSummary.netSales();
        BigDecimal discountTotal = orderSummary.discountTotal();
        BigDecimal refundTotal = orderSummary.refundTotal();

        Timestamp now = new Timestamp(System.currentTimeMillis());
        String closeStatus = "CLOSED";

        int rows = dbPosShiftPeriod.closeShift(
                companyId, shiftId, now, principalName, closeStatus,
                expectedCash, countedCash, variance,
                request.varianceReason(), request.closeNote(),
                orderCount, grossSales, netSales, discountTotal, refundTotal
        );

        if (rows == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "SHIFT_CLOSE_FAILED",
                    "Shift could not be closed — it may have been closed by another user");
        }

        Long closeCountMovementId = dbPosShiftPeriod.insertCashMovement(
                companyId, shiftId, shift.getBranchId(),
                "CLOSE_COUNT", countedCash, principalName,
                "Physical drawer count at shift close", null, null, null, null
        );

        enqueueFinanceCashDrawerCloseAfterCommit(
                companyId,
                shift.getBranchId(),
                shiftId,
                closeCountMovementId,
                countedCash,
                now,
                principalName
        );

        dbPosShiftPeriod.insertShiftEvent(
                companyId, shiftId, shift.getBranchId(),
                "SHIFT_CLOSED", principalName, null, request.closeNote(),
                "{\"expectedCash\":" + expectedCash +
                        ",\"countedCash\":" + countedCash +
                        ",\"variance\":" + variance +
                        "}"
        );
        if (notificationPilotIntegrationService != null) {
            notificationPilotIntegrationService.afterShiftClosed(
                    companyId, shift.getBranchId(), shiftId, principalName);
        }

        log.info("Closed shift {} with variance {}", shiftId, variance);
        Shift closedShift = dbPosShiftPeriod.getShiftById(companyId, shiftId);
        enrichShiftSummary(companyId, closedShift);
        return closedShift;
    }

    private void enqueueFinanceSafeDropAfterCommit(int companyId,
                                                   int branchId,
                                                   int shiftId,
                                                   Long cashMovementId,
                                                   BigDecimal amount,
                                                   Timestamp movementTime,
                                                   String principalName) {
        if (cashMovementId == null || amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }

        Runnable enqueue = () -> {
            try {
                financeOperationalPostingService.enqueueCashSafeDrop(
                        companyId,
                        branchId,
                        shiftId,
                        cashMovementId,
                        amount,
                        movementTime,
                        principalName
                );
            } catch (RuntimeException exception) {
                log.warn(
                        "Safe drop cash movement {} saved for company {} branch {}, but finance posting request was not enqueued: {}",
                        cashMovementId,
                        companyId,
                        branchId,
                        exception.getMessage()
                );
            }
        };

        runAfterCommit(enqueue);
    }

    private void enqueueFinanceCashDrawerCloseAfterCommit(int companyId,
                                                          int branchId,
                                                          int shiftId,
                                                          Long cashMovementId,
                                                          BigDecimal amount,
                                                          Timestamp movementTime,
                                                          String principalName) {
        if (cashMovementId == null || amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }

        Runnable enqueue = () -> {
            try {
                financeOperationalPostingService.enqueueCashDrawerClose(
                        companyId,
                        branchId,
                        shiftId,
                        cashMovementId,
                        amount,
                        movementTime,
                        principalName
                );
            } catch (RuntimeException exception) {
                log.warn(
                        "Cash drawer close for shift {} saved for company {} branch {}, but finance posting request was not enqueued: {}",
                        shiftId,
                        companyId,
                        branchId,
                        exception.getMessage()
                );
            }
        };

        runAfterCommit(enqueue);
    }

    private void runAfterCommit(Runnable runnable) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            runnable.run();
            return;
        }

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                runnable.run();
            }
        });
    }

    @Transactional
    public Shift forceCloseShift(int companyId, int shiftId, String reason, String principalName) {
        TenantSqlIdentifiers.requirePositive(companyId, "companyId");

        Shift shift = dbPosShiftPeriod.getShiftForUpdate(companyId, shiftId);
        Timestamp now = new Timestamp(System.currentTimeMillis());

        dbPosShiftPeriod.forceCloseShift(companyId, shiftId, now, principalName, reason);

        dbPosShiftPeriod.insertShiftEvent(
                companyId, shiftId, shift.getBranchId(),
                "SHIFT_FORCE_CLOSED", principalName, null, reason,
                "{\"status\":\"FORCE_CLOSED\"}"
        );

        log.warn("Shift {} force-closed by manager {}", shiftId, principalName);
        return dbPosShiftPeriod.getShiftById(companyId, shiftId);
    }

    // ── helpers ─────────────────────────────────────────

    private void enrichShiftSummary(int companyId, Shift shift) {
        if (shift == null) return;
        if ("OPEN".equals(shift.getStatus()) || "CLOSING".equals(shift.getStatus())) {
            ShiftOrderAggregate aggregate = dbPosOrder.summarizeShiftOrders(
                    companyId, shift.getBranchId(), shift.getShiftId());
            if (aggregate != null) {
                shift.setOrderCount(aggregate.orderCount());
                shift.setGrossSales(aggregate.grossSales());
                shift.setNetSales(aggregate.netSales());
                shift.setDiscountTotal(aggregate.discountTotal());
                shift.setRefundTotal(aggregate.refundTotal());
            }
        }
        shift.setCashMovements(dbPosShiftPeriod.getCashMovements(companyId, shift.getShiftId()));
        shift.setExpectedCash(dbPosShiftPeriod.computeExpectedCash(companyId, shift.getShiftId()));
    }

    public int getShiftBranchId(int companyId, int shiftId) {
        return dbPosShiftPeriod.getShiftBranchId(companyId, shiftId);
    }

    // ── legacy COMPATIBILITY ────────────────────────────

    @Deprecated
    public ResponseEntity<Object> startShift(int companyId, int branchId) {
        if (dbPosShiftPeriod.hasOpenShift(companyId, branchId)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body("Shift already open");
        }
        Timestamp now = new Timestamp(System.currentTimeMillis());
        dbPosShiftPeriod.insertShift(companyId, branchId, now);
        return ResponseEntity.ok("Shift started");
    }

    @Deprecated
    public String endShift(int companyId, int shiftId) {
        Timestamp now = new Timestamp(System.currentTimeMillis());
        dbPosShiftPeriod.closeShift(companyId, shiftId, now);
        return "Shift ended";
    }

    @Deprecated
    public ShiftPeriod currentShift(int companyId, CurrentShiftRequest data) {
        ShiftPeriod sp = dbPosShiftPeriod.getCurrentShift(companyId, data.branchId());
        if (sp != null) {
            // Enrich with details if requested
            if (data.getDetails()) {
                sp.setOrderShiftList(dbPosOrder.getOrdersByShiftIdLimited(
                        companyId, data.branchId(), sp.getShiftID(), 200));
                sp.setCashMovements(dbPosShiftPeriod.getCashMovements(companyId, sp.getShiftID()));
                sp.setExpectedCash(dbPosShiftPeriod.computeExpectedCash(companyId, sp.getShiftID()));
            }
        }
        return sp;
    }

    @Deprecated
    public ArrayList<Order> shiftOrdersById(int companyId, ShiftOrdersRequest data) {
        return dbPosOrder.getOrdersByShiftIdLimited(
                companyId, data.branchId(), data.spId(), 200);
    }

    @Deprecated
    public ArrayList<ShiftPeriod> shiftsByBranchId(int companyId, int branchId) {
        return dbPosShiftPeriod.getBranchShiftsLegacy(companyId, branchId);
    }
}
