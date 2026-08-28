package com.example.valueinsoftbackend.Model.Response;

import com.example.valueinsoftbackend.Model.Shift.Shift;

import java.util.List;

public record ShiftPageResponse(
        List<Shift> items,
        Integer nextBeforeShiftId,
        boolean hasMore,
        int pageSize,
        ShiftBranchSummaryResponse summary
) {
    public ShiftPageResponse(List<Shift> items,
                             Integer nextBeforeShiftId,
                             boolean hasMore,
                             int pageSize) {
        this(items, nextBeforeShiftId, hasMore, pageSize, null);
    }
}
