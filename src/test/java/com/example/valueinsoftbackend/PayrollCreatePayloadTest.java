package com.example.valueinsoftbackend;

import com.example.valueinsoftbackend.Model.Payroll.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class PayrollCreatePayloadTest {
    @Test
    void payrollFormsCanOmitServerAssignedIds() {
        var mapper = JsonMapper.builder().build();
        var adjustment = mapper.readValue("""
                {"employeeId":3,"branchId":2,"adjustmentType":"ALLOWANCE","amount":500}
                """, PayrollAdjustment.class);
        assertEquals(0, adjustment.getId());
        assertEquals(3, adjustment.getEmployeeId());
        assertEquals(500, adjustment.getAmount().intValueExact());
        assertEquals("BONUS", mapper.readValue("{\"code\":\"BONUS\"}", PayrollAllowanceType.class).getCode());
        assertEquals("LATE", mapper.readValue("{\"code\":\"LATE\"}", PayrollDeductionType.class).getCode());
        assertTrue(mapper.readValue("{\"autoIncludeAttendance\":true}", PayrollSettings.class).isAutoIncludeAttendance());
        assertEquals("CASH", mapper.readValue("{\"paymentMethod\":\"CASH\"}", PayrollPayment.class).getPaymentMethod());
    }
}
