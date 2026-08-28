package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.DatabaseRequests.DbPOS.DbPosOrder;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Response.OrderHeaderPageResponse;
import com.example.valueinsoftbackend.Model.Response.OrderHeaderResponse;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

@Service
public class OrderHistoryService {

    static final int DEFAULT_PAGE_SIZE = 50;
    static final int MAX_PAGE_SIZE = 200;
    static final int MAX_LIVE_RANGE_DAYS = 31;

    private final DbPosOrder orders;

    public OrderHistoryService(DbPosOrder orders) {
        this.orders = orders;
    }

    public OrderHeaderPageResponse byPeriod(int companyId,
                                            int branchId,
                                            LocalDateTime from,
                                            LocalDateTime to,
                                            Integer beforeOrderId,
                                            Integer requestedSize) {
        if (from == null || to == null || from.isAfter(to)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "POS_ORDER_RANGE_INVALID",
                    "from must be on or before to");
        }
        if (Duration.between(from, to).compareTo(Duration.ofDays(MAX_LIVE_RANGE_DAYS)) > 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "POS_ORDER_RANGE_TOO_LARGE",
                    "Live order history is limited to 31 days");
        }
        int pageSize = normalizeSize(requestedSize);
        return page(orders.findOrderHeadersByPeriod(
                companyId,
                branchId,
                Timestamp.valueOf(from),
                Timestamp.valueOf(to),
                beforeOrderId,
                pageSize + 1), pageSize);
    }

    public OrderHeaderPageResponse byClient(int companyId,
                                            int branchId,
                                            int clientId,
                                            Integer beforeOrderId,
                                            Integer requestedSize) {
        int pageSize = normalizeSize(requestedSize);
        return page(orders.findOrderHeadersByClient(
                companyId, branchId, clientId, beforeOrderId, pageSize + 1), pageSize);
    }

    public OrderHeaderPageResponse byShift(int companyId,
                                           int branchId,
                                           int shiftId,
                                           Integer beforeOrderId,
                                           Integer requestedSize) {
        int pageSize = normalizeSize(requestedSize);
        return page(orders.findOrderHeadersByShift(
                companyId, branchId, shiftId, beforeOrderId, pageSize + 1), pageSize);
    }

    private int normalizeSize(Integer requestedSize) {
        if (requestedSize == null) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(Math.max(1, requestedSize), MAX_PAGE_SIZE);
    }

    private OrderHeaderPageResponse page(List<OrderHeaderResponse> fetched, int pageSize) {
        List<OrderHeaderResponse> safe = fetched == null ? List.of() : fetched;
        boolean hasMore = safe.size() > pageSize;
        List<OrderHeaderResponse> items = hasMore
                ? List.copyOf(safe.subList(0, pageSize))
                : List.copyOf(safe);
        Integer nextCursor = hasMore && !items.isEmpty()
                ? items.get(items.size() - 1).orderId()
                : null;
        return new OrderHeaderPageResponse(items, nextCursor, hasMore, pageSize);
    }
}
