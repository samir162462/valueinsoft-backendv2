package com.example.valueinsoftbackend.reporting.anomaly;

import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.Service.operations.DatabaseQuietHoursPolicy;
import com.example.valueinsoftbackend.fx.repository.FxSchedulerLockRepository;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AnomalyDetectionJobTest {

    @Test
    void quietHoursSkipBeforeSchedulerLockOrTenantQuery() {
        DbCompany dbCompany = mock(DbCompany.class);
        AnomalyDetectionService detectionService = mock(AnomalyDetectionService.class);
        FxSchedulerLockRepository lockRepository = mock(FxSchedulerLockRepository.class);
        DatabaseQuietHoursPolicy quietHoursPolicy = mock(DatabaseQuietHoursPolicy.class);
        when(quietHoursPolicy.tryAcquireBackgroundExecution(
                "reporting-anomaly-detection")).thenReturn(false);
        AnomalyDetectionJob job = new AnomalyDetectionJob(
                dbCompany,
                detectionService,
                lockRepository,
                quietHoursPolicy,
                600_000L,
                3,
                "UTC");

        job.detectAllTenants();

        verify(quietHoursPolicy).tryAcquireBackgroundExecution(
                "reporting-anomaly-detection");
        verifyNoInteractions(dbCompany, detectionService, lockRepository);
    }
}
