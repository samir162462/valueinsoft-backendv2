package com.example.valueinsoftbackend.Service.branch;

import com.example.valueinsoftbackend.DatabaseRequests.DbBranchOnboarding;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Service.SubscriptionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BranchOnboardingServiceTest {

    private DbBranchOnboarding repository;
    private SubscriptionService subscriptionService;
    private BranchOnboardingService service;
    private Map<String, String> savedProgress;

    @BeforeEach
    void setUp() {
        repository = mock(DbBranchOnboarding.class);
        subscriptionService = mock(SubscriptionService.class);
        service = new BranchOnboardingService(repository, subscriptionService);
        savedProgress = new HashMap<>();

        when(repository.getReadiness(42, 7)).thenReturn(new DbBranchOnboarding.ReadinessSnapshot(
                "Downtown", true, true, true, 0, 0, 1, 1));
        when(repository.getProgress(42, 7)).thenAnswer(ignored -> new HashMap<>(savedProgress));
        when(subscriptionService.isActive(7)).thenReturn(Map.of("active", true, "status", "active"));
        doAnswer(invocation -> {
            savedProgress.put(invocation.getArgument(2), invocation.getArgument(3));
            return null;
        }).when(repository).saveProgress(anyInt(), anyInt(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void derivesAutomaticStepsAndResumesAtFirstUnresolvedOptionalStep() {
        var result = service.getOnboarding(42, 7);

        assertEquals("in_progress", result.overallStatus());
        assertEquals("suppliers", result.nextStepKey());
        assertEquals("completed", result.steps().get(0).status());
        assertEquals("completed", result.steps().get(3).status());
        assertEquals("pending", result.steps().get(4).status());
        assertEquals(6, result.completedSteps());
        assertEquals(9, result.totalSteps());
    }

    @Test
    void skippedOptionalStepsCanBePersistedAndBranchCanThenLaunch() {
        service.updateStep(42, 7, "suppliers", "skipped", "owner@example.com");
        service.updateStep(42, 7, "inventory", "skipped", "owner@example.com");

        var readyToLaunch = service.getOnboarding(42, 7);
        assertEquals("launch", readyToLaunch.nextStepKey());

        var launched = service.updateStep(42, 7, "launch", "completed", "owner@example.com");
        assertEquals("completed", launched.overallStatus());
        assertEquals(null, launched.nextStepKey());
    }

    @Test
    void launchIsRejectedWhileAnEarlierStepIsPending() {
        ApiException exception = assertThrows(ApiException.class,
                () -> service.updateStep(42, 7, "launch", "completed", "owner@example.com"));

        assertEquals("ONBOARDING_PREREQUISITES_INCOMPLETE", exception.getCode());
    }
}
