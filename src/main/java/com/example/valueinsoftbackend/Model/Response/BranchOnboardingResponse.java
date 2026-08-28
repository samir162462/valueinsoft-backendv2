package com.example.valueinsoftbackend.Model.Response;

import java.util.List;

public record BranchOnboardingResponse(
        int companyId,
        int branchId,
        String branchName,
        String overallStatus,
        int completedSteps,
        int totalSteps,
        int progressPercent,
        String nextStepKey,
        List<BranchOnboardingStepResponse> steps
) {
}
