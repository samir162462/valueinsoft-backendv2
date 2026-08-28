package com.example.valueinsoftbackend.reporting.job;

import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.Service.operations.DatabaseQuietHoursPolicy;
import com.example.valueinsoftbackend.fx.repository.FxSchedulerLockRepository;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ReportFactRefreshJobTest {

    @Test
    void quietHoursSkipBeforeSchedulerLockOrTenantQuery() {
        DbCompany dbCompany = mock(DbCompany.class);
        ReportFactRefreshService refreshService = mock(ReportFactRefreshService.class);
        FxSchedulerLockRepository lockRepository = mock(FxSchedulerLockRepository.class);
        DatabaseQuietHoursPolicy quietHoursPolicy = mock(DatabaseQuietHoursPolicy.class);
        when(quietHoursPolicy.tryAcquireBackgroundExecution(
                "reporting-fact-refresh-intraday")).thenReturn(false);
        ReportFactRefreshJob job = new ReportFactRefreshJob(
                dbCompany,
                refreshService,
                lockRepository,
                quietHoursPolicy,
                60_000L,
                600_000L,
                7,
                "UTC");

        job.refreshCurrentDay();

        verify(quietHoursPolicy).tryAcquireBackgroundExecution(
                "reporting-fact-refresh-intraday");
        verifyNoInteractions(dbCompany, refreshService, lockRepository);
    }
}
