package com.example.valueinsoftbackend.Model.Response;

import java.sql.Timestamp;

/**
 * Lightweight POS history projection. Order lines are intentionally excluded;
 * callers fetch one order's details from the existing detail endpoint.
 */
public record OrderHeaderResponse(
        int orderId,
        Timestamp orderTime,
        String clientName,
        String orderType,
        int orderDiscount,
        int orderTotal,
        String salesUser,
        int branchId,
        Integer clientId,
        int orderIncome,
        int orderBouncedBack,
        Integer shiftId,
        String receiptNumber
) {
}
