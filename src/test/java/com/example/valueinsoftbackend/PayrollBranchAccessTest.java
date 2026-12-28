package com.example.valueinsoftbackend;

import com.example.valueinsoftbackend.Controller.PayrollController;
import com.example.valueinsoftbackend.DatabaseRequests.DbPayroll;
import com.example.valueinsoftbackend.Model.Payroll.PayrollRun;
import com.example.valueinsoftbackend.Service.payroll.PayrollRunService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.Test;

import java.util.List;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class PayrollBranchAccessTest {
    @Test
    void restrictedManagerCannotReadOrRecalculateAnotherBranchOrListAll() {
        var auth = mock(AuthorizationService.class);
        var db = mock(DbPayroll.class);
        var runs = mock(PayrollRunService.class);
        var controller = new PayrollController(auth, db, null, null, null, null, null, runs, null, null, null, null);
        var other = new PayrollRun();
        other.setBranchId(2);
        when(runs.get(1, 3L)).thenReturn(other);
        when(db.companyBranchIds(1)).thenReturn(List.of(1, 2));
        doThrow(SecurityException.class).when(auth)
                .assertAuthenticatedCapability(eq("manager"), eq(1), eq(2), anyString());
        assertThrows(SecurityException.class, () -> controller.run(() -> "manager", 1, 3L));
        assertThrows(SecurityException.class, () -> controller.recalculateRun(() -> "manager", 1, 3L));
        assertThrows(SecurityException.class, () -> controller.runs(() -> "manager", 1, null, null));
        verify(runs, never()).recalculate("manager", 1, 3L);
        controller.runs(() -> "manager", 1, 1, null);
        verify(runs).list(1, 1, null);
    }
}
