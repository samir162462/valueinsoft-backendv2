package com.example.valueinsoftbackend.Service.hr;

import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.Service.HRService;
import com.example.valueinsoftbackend.Service.operations.DatabaseQuietHoursPolicy;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AttendanceAutoCloseJobTest {

    @Test
    void quietHoursSkipBeforeCompaniesAreQueried() {
        DbCompany dbCompany = mock(DbCompany.class);
        HRService hrService = mock(HRService.class);
        DatabaseQuietHoursPolicy quietHoursPolicy = mock(DatabaseQuietHoursPolicy.class);
        when(quietHoursPolicy.tryAcquireBackgroundExecution("attendance-auto-close"))
                .thenReturn(false);
        AttendanceAutoCloseJob job = new AttendanceAutoCloseJob(
                dbCompany, hrService, quietHoursPolicy, 60_000L);

        job.sweepAllTenants();

        verify(quietHoursPolicy).tryAcquireBackgroundExecution("attendance-auto-close");
        verifyNoInteractions(dbCompany, hrService);
    }
}
