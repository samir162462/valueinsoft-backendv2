package com.example.valueinsoftbackend.Model.Response;

public record BranchCreationResponse(
        int branchId,
        boolean created,
        boolean billingRequired,
        String status,
        String title
) {
}
