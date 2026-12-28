package com.example.valueinsoftbackend;

import com.example.valueinsoftbackend.Model.HR.Employee;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class EmployeePrivacyTest {
    @Test
    void employeeResponsesAndLogsOmitPinMaterial() throws Exception {
        Employee employee = new Employee();
        employee.setEmployeeCode("QA-1");
        employee.setPinHash("private-test-value");
        for (String output : List.of(
                JsonMapper.builder().build().writeValueAsString(List.of(employee)),
                new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(employee),
                employee.toString())) {
            assertTrue(output.contains("QA-1"));
            assertFalse(output.contains("pinHash"));
            assertFalse(output.contains("private-test-value"));
        }
    }
}
