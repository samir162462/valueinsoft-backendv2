package com.example.valueinsoftbackend.Service.branch;

import com.example.valueinsoftbackend.DatabaseRequests.DbBranchOnboarding;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Response.BranchOnboardingResponse;
import com.example.valueinsoftbackend.Model.Response.BranchOnboardingStepResponse;
import com.example.valueinsoftbackend.Service.SubscriptionService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class BranchOnboardingService {

    private static final Set<String> OPTIONAL_STEPS = Set.of("suppliers", "inventory", "team");
    private static final Set<String> MUTABLE_STEPS = Set.of("suppliers", "inventory", "team", "launch");

    private final DbBranchOnboarding dbBranchOnboarding;
    private final SubscriptionService subscriptionService;

    public BranchOnboardingService(DbBranchOnboarding dbBranchOnboarding,
                                   SubscriptionService subscriptionService) {
        this.dbBranchOnboarding = dbBranchOnboarding;
        this.subscriptionService = subscriptionService;
    }

    public BranchOnboardingResponse getOnboarding(int companyId, int branchId) {
        DbBranchOnboarding.ReadinessSnapshot readiness = dbBranchOnboarding.getReadiness(companyId, branchId);
        Map<String, String> savedProgress = dbBranchOnboarding.getProgress(companyId, branchId);
        Map<String, Object> billing = subscriptionService.isActive(branchId);
        boolean billingReady = billing != null && Boolean.TRUE.equals(billing.get("active"));

        List<BranchOnboardingStepResponse> steps = new ArrayList<>();
        steps.add(step("branch", readyStatus(readiness.branchStorageReady()), true, false, true, 1, null));
        steps.add(step("billing", readyStatus(billingReady), true, false, true, billingReady ? 1 : 0, "MainCompanySettings"));
        steps.add(step("categories", readyStatus(readiness.categoriesReady()), true, false, true,
                readiness.categoriesReady() ? 1 : 0, "addCategory"));
        steps.add(step("finance", readyStatus(readiness.financeReady()), true, false, true,
                readiness.financeReady() ? 1 : 0, "FinanceSetup"));
        steps.add(optionalStep("suppliers", readiness.supplierCount(), savedProgress, "Suppliers"));
        steps.add(optionalStep("inventory", readiness.inventoryItemCount(), savedProgress, "AddInventoryItem"));
        steps.add(optionalStep("team", readiness.teamMemberCount(), savedProgress, "addUser"));
        steps.add(step("operations", readyStatus(readiness.activeShiftCount() > 0), true, false, true,
                readiness.activeShiftCount(), "HRShifts"));

        boolean prerequisitesResolved = steps.stream().allMatch(this::isResolved);
        String launchStatus = prerequisitesResolved
                && "completed".equals(savedProgress.get("launch")) ? "completed" : "pending";
        steps.add(step("launch", launchStatus, true, false, false, launchStatus.equals("completed") ? 1 : 0, "MainPosView"));

        int completed = (int) steps.stream().filter(this::isResolved).count();
        int total = steps.size();
        String nextStep = steps.stream().filter(candidate -> !isResolved(candidate))
                .map(BranchOnboardingStepResponse::key)
                .findFirst()
                .orElse(null);
        boolean complete = completed == total;

        return new BranchOnboardingResponse(
                companyId,
                branchId,
                readiness.branchName(),
                complete ? "completed" : "in_progress",
                completed,
                total,
                Math.round((completed * 100f) / total),
                nextStep,
                List.copyOf(steps)
        );
    }

    @Transactional
    public BranchOnboardingResponse updateStep(int companyId,
                                               int branchId,
                                               String stepKey,
                                               String requestedStatus,
                                               String actor) {
        String normalizedStep = normalize(stepKey);
        String normalizedStatus = normalize(requestedStatus);
        if (!MUTABLE_STEPS.contains(normalizedStep)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "ONBOARDING_STEP_SYSTEM_MANAGED",
                    "This setup step is completed automatically");
        }
        if (OPTIONAL_STEPS.contains(normalizedStep)
                && !Set.of("pending", "skipped").contains(normalizedStatus)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "ONBOARDING_STEP_STATUS_INVALID",
                    "Optional setup steps can be skipped or restored to pending");
        }
        if ("launch".equals(normalizedStep)) {
            if (!"completed".equals(normalizedStatus)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "ONBOARDING_LAUNCH_STATUS_INVALID",
                        "The launch step can only be completed");
            }
            BranchOnboardingResponse current = getOnboarding(companyId, branchId);
            boolean unresolved = current.steps().stream()
                    .filter(step -> !"launch".equals(step.key()))
                    .anyMatch(step -> !isResolved(step));
            if (unresolved) {
                throw new ApiException(HttpStatus.CONFLICT, "ONBOARDING_PREREQUISITES_INCOMPLETE",
                        "Resolve every setup step before launching the branch");
            }
        }

        dbBranchOnboarding.saveProgress(companyId, branchId, normalizedStep, normalizedStatus, actor);
        return getOnboarding(companyId, branchId);
    }

    private BranchOnboardingStepResponse optionalStep(String key,
                                                      int itemCount,
                                                      Map<String, String> progress,
                                                      String viewId) {
        String savedStatus = progress.get(key);
        String status = itemCount > 0 ? "completed" : "skipped".equals(savedStatus) ? "skipped" : "pending";
        return step(key, status, false, true, false, itemCount, viewId);
    }

    private BranchOnboardingStepResponse step(String key,
                                              String status,
                                              boolean required,
                                              boolean skippable,
                                              boolean systemManaged,
                                              int itemCount,
                                              String viewId) {
        return new BranchOnboardingStepResponse(key, status, required, skippable, systemManaged, itemCount, viewId);
    }

    private boolean isResolved(BranchOnboardingStepResponse step) {
        return "completed".equals(step.status()) || "skipped".equals(step.status());
    }

    private String readyStatus(boolean ready) {
        return ready ? "completed" : "pending";
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
