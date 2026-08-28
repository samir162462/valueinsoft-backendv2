package com.example.valueinsoftbackend.Model.Response;

public record BranchOnboardingStepResponse(
        String key,
        String status,
        boolean required,
        boolean skippable,
        boolean systemManaged,
        int itemCount,
        String viewId
) {
}
