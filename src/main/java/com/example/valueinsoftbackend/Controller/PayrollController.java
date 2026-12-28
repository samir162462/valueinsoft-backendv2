package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.DatabaseRequests.DbPayroll;
import com.example.valueinsoftbackend.DatabaseRequests.DbHR;
import com.example.valueinsoftbackend.Model.Payroll.*;
import com.example.valueinsoftbackend.Service.*;
import com.example.valueinsoftbackend.Service.payroll.*;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import com.example.valueinsoftbackend.Service.operations.HeavyOperationAdmissionController;
import com.example.valueinsoftbackend.Service.operations.HeavyOperationAdmissionController.Operation;
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.security.Principal;
import java.sql.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/payroll")
public class PayrollController {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PayrollController.class);

    private final AuthorizationService authorizationService;
    private final DbPayroll dbPayroll;
    private final DbHR dbHR;
    private final PayrollSettingsService settingsService;
    private final PayrollSalaryProfileService salaryProfileService;
    private final CurrentSalaryService currentSalaryService;
    private final PayrollAdjustmentService adjustmentService;
    private final PayrollRunService runService;
    private final PayrollPostingService postingService;
    private final PayrollPaymentService paymentService;
    private final PayrollAutomationService automationService;
    private final HeavyOperationAdmissionController heavyOperations;

    public PayrollController(AuthorizationService authorizationService,
                             DbPayroll dbPayroll,
                             DbHR dbHR,
                             PayrollSettingsService settingsService,
                             PayrollSalaryProfileService salaryProfileService,
                             CurrentSalaryService currentSalaryService,
                             PayrollAdjustmentService adjustmentService,
                             PayrollRunService runService,
                             PayrollPostingService postingService,
                             PayrollPaymentService paymentService,
                             PayrollAutomationService automationService,
                             HeavyOperationAdmissionController heavyOperations) {
        this.authorizationService = authorizationService;
        this.dbPayroll = dbPayroll;
        this.dbHR = dbHR;
        this.settingsService = settingsService;
        this.salaryProfileService = salaryProfileService;
        this.currentSalaryService = currentSalaryService;
        this.adjustmentService = adjustmentService;
        this.runService = runService;
        this.postingService = postingService;
        this.paymentService = paymentService;
        this.automationService = automationService;
        this.heavyOperations = heavyOperations;
    }

    @GetMapping("/{companyId}/settings")
    public PayrollSettings getSettings(Principal principal, @PathVariable int companyId) {
        authorize(principal, companyId, null, "payroll.settings.read");
        return settingsService.get(companyId);
    }

    @PutMapping("/{companyId}/settings")
    public PayrollSettings updateSettings(Principal principal, @PathVariable int companyId, @RequestBody PayrollSettings settings) {
        authorize(principal, companyId, null, "payroll.settings.edit");
        settings.setCompanyId(companyId);
        return settingsService.update(principal.getName(), settings);
    }

    @GetMapping("/{companyId}/current-salaries")
    public List<CurrentSalaryView> currentSalaries(Principal principal,
                                                   @PathVariable int companyId,
                                                   @RequestParam(required = false) Integer branchId,
                                                   @RequestParam(required = false, defaultValue = "ALL") String filter) {
        authorizeScope(principal, companyId, branchId, "payroll.profile.read");
        return currentSalaryService.listAll(companyId, branchId, filter, principal.getName());
    }

    @GetMapping("/{companyId}/salary-profiles")
    public List<PayrollSalaryProfile> salaryProfiles(Principal principal,
                                                     @PathVariable int companyId,
                                                     @RequestParam(required = false) Integer branchId,
                                                     @RequestParam(required = false) Integer employeeId,
                                                     @RequestParam(required = false) Boolean activeOnly) {
        authorizeScope(principal, companyId, branchId, "payroll.profile.read");
        return salaryProfileService.listByCompany(companyId, branchId, employeeId, activeOnly);
    }

    @PostMapping("/{companyId}/salary-profiles")
    public PayrollSalaryProfile createSalaryProfile(Principal principal, @PathVariable int companyId, @RequestBody PayrollSalaryProfile profile) {
        int branchId = authoritativeBranch(companyId, profile.getUserId(), profile.getBranchId());
        authorizeScope(principal, companyId, branchId, "payroll.profile.create");
        profile.setCompanyId(companyId);
        profile.setBranchId(branchId);
        return salaryProfileService.create(principal.getName(), profile);
    }

    @PutMapping("/{companyId}/salary-profiles/{id}")
    public PayrollSalaryProfile updateSalaryProfile(Principal principal,
                                                    @PathVariable int companyId,
                                                    @PathVariable long id,
                                                    @RequestBody PayrollSalaryProfile profile) {
        PayrollSalaryProfile existing = salaryProfileService.get(companyId, id);
        authorizeScope(principal, companyId, existing.getBranchId(), "payroll.profile.edit");
        profile.setCompanyId(companyId);
        profile.setBranchId(existing.getBranchId());
        return salaryProfileService.update(principal.getName(), id, profile);
    }

    @PostMapping("/{companyId}/salary-profiles/{id}/deactivate")
    public PayrollSalaryProfile deactivateSalaryProfile(Principal principal, @PathVariable int companyId, @PathVariable long id) {
        authorize(principal, companyId, null, "payroll.profile.deactivate");
        authorizeScope(principal, companyId, salaryProfileService.get(companyId, id).getBranchId(), "payroll.profile.deactivate");
        return salaryProfileService.deactivate(principal.getName(), companyId, id);
    }

    @GetMapping("/{companyId}/allowance-types")
    public List<PayrollAllowanceType> allowanceTypes(Principal principal,
                                                     @PathVariable int companyId,
                                                     @RequestParam(required = false) Boolean activeOnly) {
        authorize(principal, companyId, null, "payroll.profile.read");
        return dbPayroll.listAllowanceTypes(companyId, activeOnly);
    }

    @PostMapping("/{companyId}/allowance-types")
    public PayrollAllowanceType createAllowanceType(Principal principal, @PathVariable int companyId, @RequestBody PayrollAllowanceType type) {
        authorize(principal, companyId, null, "payroll.profile.create");
        type.setCompanyId(companyId);
        type.setCreatedBy(principal.getName());
        type.setUpdatedBy(principal.getName());
        int id = dbPayroll.createAllowanceType(type);
        return dbPayroll.getAllowanceType(companyId, id);
    }

    @GetMapping("/{companyId}/deduction-types")
    public List<PayrollDeductionType> deductionTypes(Principal principal,
                                                     @PathVariable int companyId,
                                                     @RequestParam(required = false) Boolean activeOnly) {
        authorize(principal, companyId, null, "payroll.profile.read");
        return dbPayroll.listDeductionTypes(companyId, activeOnly);
    }

    @PostMapping("/{companyId}/deduction-types")
    public PayrollDeductionType createDeductionType(Principal principal, @PathVariable int companyId, @RequestBody PayrollDeductionType type) {
        authorize(principal, companyId, null, "payroll.profile.create");
        type.setCompanyId(companyId);
        type.setCreatedBy(principal.getName());
        type.setUpdatedBy(principal.getName());
        int id = dbPayroll.createDeductionType(type);
        return dbPayroll.getDeductionType(companyId, id);
    }

    @GetMapping("/{companyId}/adjustments")
    public List<PayrollAdjustment> adjustments(Principal principal,
                                               @PathVariable int companyId,
                                               @RequestParam(required = false) Integer branchId,
                                               @RequestParam(required = false) Integer employeeId,
                                               @RequestParam(required = false) String status) {
        authorizeScope(principal, companyId, branchId, "payroll.adjustment.read");
        return adjustmentService.list(companyId, branchId, employeeId, status);
    }

    @PostMapping("/{companyId}/adjustments")
    public PayrollAdjustment createAdjustment(Principal principal, @PathVariable int companyId, @RequestBody PayrollAdjustment adjustment) {
        int branchId = authoritativeBranch(companyId, adjustment.getUserId(), adjustment.getBranchId());
        authorizeScope(principal, companyId, branchId, "payroll.adjustment.create");
        adjustment.setCompanyId(companyId);
        adjustment.setBranchId(branchId);
        return adjustmentService.create(principal.getName(), adjustment);
    }

    @PostMapping("/{companyId}/adjustments/{id}/approve")
    public PayrollAdjustment approveAdjustment(Principal principal, @PathVariable int companyId, @PathVariable long id) {
        authorize(principal, companyId, null, "payroll.adjustment.approve");
        authorizeScope(principal, companyId, adjustmentService.get(companyId, id).getBranchId(), "payroll.adjustment.approve");
        return adjustmentService.approve(principal.getName(), companyId, id);
    }

    @PostMapping("/{companyId}/adjustments/{id}/reject")
    public PayrollAdjustment rejectAdjustment(Principal principal, @PathVariable int companyId, @PathVariable long id) {
        authorize(principal, companyId, null, "payroll.adjustment.approve");
        authorizeScope(principal, companyId, adjustmentService.get(companyId, id).getBranchId(), "payroll.adjustment.approve");
        return adjustmentService.reject(principal.getName(), companyId, id);
    }

    @PostMapping("/{companyId}/adjustments/{id}/cancel")
    public PayrollAdjustment cancelAdjustment(Principal principal, @PathVariable int companyId, @PathVariable long id) {
        authorize(principal, companyId, null, "payroll.adjustment.approve");
        authorizeScope(principal, companyId, adjustmentService.get(companyId, id).getBranchId(), "payroll.adjustment.approve");
        return adjustmentService.cancel(principal.getName(), companyId, id);
    }

    @PostMapping("/{companyId}/runs/generate")
    public PayrollRun generateRun(Principal principal, @PathVariable int companyId, @RequestBody PayrollRun run) {
        authorizeScope(principal, companyId, run.getBranchId(), "payroll.run.create");
        run.setCompanyId(companyId);
        return runService.generate(principal.getName(), run);
    }

    @PostMapping("/{companyId}/runs/ensure-current")
    public List<PayrollRun> ensureCurrentRuns(Principal principal,
                                              @PathVariable int companyId,
                                              @RequestParam(required = false) Integer branchId) {
        authorizeScope(principal, companyId, branchId, "payroll.run.create");
        return automationService.ensureCurrentRuns(principal.getName(), companyId, branchId);
    }

    @GetMapping("/{companyId}/runs")
    public List<PayrollRun> runs(Principal principal,
                                 @PathVariable int companyId,
                                 @RequestParam(required = false) Integer branchId,
                                 @RequestParam(required = false) String status) {
        authorizeScope(principal, companyId, branchId, "payroll.run.read");
        return runService.list(companyId, branchId, status);
    }

    @GetMapping("/{companyId}/runs/{id}")
    public PayrollRun run(Principal principal, @PathVariable int companyId, @PathVariable long id) {
        authorizeRun(principal, companyId, id, "payroll.run.read");
        return runService.get(companyId, id);
    }

    @GetMapping("/{companyId}/runs/{id}/lines")
    public List<PayrollRunLine> runLines(Principal principal, @PathVariable int companyId, @PathVariable long id) {
        authorizeRun(principal, companyId, id, "payroll.run.read");
        return runService.listLines(companyId, id);
    }

    @GetMapping("/{companyId}/runs/{id}/attendance-snapshots")
    public List<PayrollAttendanceSnapshot> attendanceSnapshots(Principal principal,
                                                               @PathVariable int companyId,
                                                               @PathVariable long id) {
        authorizeRun(principal, companyId, id, "payroll.run.read");
        runService.get(companyId, id);
        return dbPayroll.listAttendanceSnapshots(companyId, id);
    }

    @PostMapping("/{companyId}/runs/{id}/recalculate")
    public PayrollRun recalculateRun(Principal principal, @PathVariable int companyId, @PathVariable long id) {
        authorizeRun(principal, companyId, id, "payroll.run.recalculate");
        return runService.recalculate(principal.getName(), companyId, id);
    }

    @PostMapping("/{companyId}/runs/{id}/approve")
    public PayrollRun approveRun(Principal principal, @PathVariable int companyId, @PathVariable long id) {
        authorizeRun(principal, companyId, id, "payroll.run.approve");
        return runService.approve(principal.getName(), companyId, id);
    }

    @PostMapping("/{companyId}/runs/{id}/post-to-finance")
    public PayrollRun postRunToFinance(Principal principal,
                                       @PathVariable int companyId,
                                       @PathVariable long id,
                                       @RequestParam(required = false) UUID fiscalPeriodId) {
        authorizeRun(principal, companyId, id, "payroll.run.post");
        return runService.postToFinance(principal.getName(), companyId, id, fiscalPeriodId, postingService);
    }

    @PostMapping("/{companyId}/runs/{id}/cancel")
    public PayrollRun cancelRun(Principal principal, @PathVariable int companyId, @PathVariable long id) {
        authorizeRun(principal, companyId, id, "payroll.run.recalculate");
        return runService.cancel(principal.getName(), companyId, id);
    }

    @PostMapping("/{companyId}/runs/{id}/reverse")
    public PayrollRun reverseRun(Principal principal, @PathVariable int companyId, @PathVariable long id) {
        authorizeRun(principal, companyId, id, "payroll.run.reverse");
        return runService.reverse(principal.getName(), companyId, id);
    }

    @PostMapping("/{companyId}/runs/{id}/payments/pay-all")
    public PayrollPayment payAll(Principal principal,
                                 @PathVariable int companyId,
                                 @PathVariable long id,
                                 @RequestParam(required = false) UUID fiscalPeriodId,
                                 @RequestBody PayrollPayment payment) {
        authorizeRun(principal, companyId, id, "payroll.payment.create");
        return paymentService.payAll(principal.getName(), companyId, id, payment, fiscalPeriodId);
    }

    @PostMapping("/{companyId}/runs/{id}/payments/pay-employee")
    public PayrollPayment payEmployee(Principal principal,
                                      @PathVariable int companyId,
                                      @PathVariable long id,
                                      @RequestParam(required = false) UUID fiscalPeriodId,
                                      @RequestBody Map<String, Object> payload) {
        authorizeRun(principal, companyId, id, "payroll.payment.create");
        return paymentService.payEmployee(
                principal.getName(),
                companyId,
                id,
                longValue(payload.get("payrollRunLineId")),
                decimalValue(payload.get("paidAmount")),
                Date.valueOf(String.valueOf(payload.get("paymentDate"))),
                stringValue(payload.get("paymentMethod")),
                stringValue(payload.get("currencyCode")),
                fiscalPeriodId);
    }

    @GetMapping("/{companyId}/runs/{id}/payments")
    public List<PayrollPayment> payments(Principal principal, @PathVariable int companyId, @PathVariable long id) {
        authorizeRun(principal, companyId, id, "payroll.payment.read");
        return paymentService.list(companyId, id);
    }

    @GetMapping("/{companyId}/payments/{paymentId}/lines")
    public List<PayrollPaymentLine> paymentLines(Principal principal, @PathVariable int companyId, @PathVariable long paymentId) {
        authorize(principal, companyId, null, "payroll.payment.read");
        PayrollPayment payment = dbPayroll.getPayment(companyId, paymentId);
        if (payment == null) {
            throw new com.example.valueinsoftbackend.ExceptionPack.ApiException(
                    org.springframework.http.HttpStatus.NOT_FOUND, "PAYROLL_PAYMENT_NOT_FOUND", "Payment not found");
        }
        authorizeRun(principal, companyId, payment.getPayrollRunId(), "payroll.payment.read");
        return paymentService.listLines(companyId, paymentId);
    }

    @GetMapping("/{companyId}/audit-log")
    public List<PayrollAuditLog> auditLog(Principal principal,
                                          @PathVariable int companyId,
                                          @RequestParam(required = false) String entityType,
                                          @RequestParam(required = false) String entityId) {
        authorizeScope(principal, companyId, null, "payroll.audit.read");
        return dbPayroll.listAuditLogs(companyId, entityType, entityId);
    }

    @GetMapping(value = "/{companyId}/runs/{id}/payslips/{employeeId}", produces = MediaType.APPLICATION_PDF_VALUE)
    public ResponseEntity<byte[]> payslip(Principal principal,
                                          @PathVariable int companyId,
                                          @PathVariable long id,
                                          @PathVariable int employeeId) {
        authorizeRun(principal, companyId, id, "payroll.run.read");
        byte[] pdf = heavyOperations.execute(companyId, Operation.PDF, () -> {
            PayrollRun run = runService.get(companyId, id);
            PayrollRunLine line = runService.listLines(companyId, id).stream()
                    .filter(item -> item.getEmployeeId() == employeeId)
                    .findFirst()
                    .orElseThrow(() -> new com.example.valueinsoftbackend.ExceptionPack.ApiException(
                            org.springframework.http.HttpStatus.NOT_FOUND,
                            "PAYROLL_PAYSLIP_NOT_FOUND",
                            "Payslip line was not found"));
            // openhtmltopdf parses this as XML: must be well-formed XHTML (uppercase DOCTYPE, all tags closed).
            String html = "<!DOCTYPE html><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>Payslip</title><style>" +
                    "body{font-family:Arial,sans-serif;margin:32px;color:#17202a}table{border-collapse:collapse;width:100%;margin-top:18px}td,th{border:1px solid #d9e2ec;padding:10px;text-align:left}h1{margin-bottom:4px}.muted{color:#64748b}" +
                    "</style></head><body><h1>Payslip</h1><div class='muted'>" + escape(run.getRunLabel()) + " · " + run.getPeriodStart() + " to " + run.getPeriodEnd() + "</div>" +
                    "<table><tbody>" +
                    row("Employee ID", String.valueOf(line.getEmployeeId())) +
                    row("Base salary", String.valueOf(line.getBaseSalary())) +
                    row("Allowances", String.valueOf(line.getTotalAllowances())) +
                    row("Deductions", String.valueOf(line.getTotalDeductions())) +
                    row("Gross salary", String.valueOf(line.getGrossSalary())) +
                    row("Net salary", String.valueOf(line.getNetSalary())) +
                    row("Paid amount", String.valueOf(line.getPaidAmount())) +
                    row("Remaining amount", String.valueOf(line.getRemainingAmount())) +
                    "</tbody></table></body></html>";
            return renderPdf(html);
        });
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=payslip-" + id + "-" + employeeId + ".pdf")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
    }

    private void authorizeRun(Principal principal, int companyId, long runId, String capability) {
        authorize(principal, companyId, null, capability);
        authorizeScope(principal, companyId, runService.get(companyId, runId).getBranchId(), capability);
    }

    private void authorizeScope(Principal principal, int companyId, Integer branchId, String capability) {
        authorize(principal, companyId, branchId, capability);
        // An omitted filter reads or changes all branches, even for a single company-wide run.
        if (branchId == null) {
            for (int branch : dbPayroll.companyBranchIds(companyId)) {
                authorize(principal, companyId, branch, capability);
            }
        }
    }

    private void authorize(Principal principal, int companyId, Integer branchId, String capability) {
        authorizationService.assertAuthenticatedCapability(principal.getName(), companyId, branchId, capability);
    }

    private int authoritativeBranch(int companyId, Integer userId, Integer legacyBranchId) {
        if (userId != null) {
            var employee = dbHR.getEmployeeByUser(companyId, userId);
            if (employee == null || !employee.isActive()) {
                throw new com.example.valueinsoftbackend.ExceptionPack.ApiException(
                        org.springframework.http.HttpStatus.BAD_REQUEST,
                        "PAYROLL_COMPANY_USER_REQUIRED",
                        "Payroll can only use an active user assigned to this company");
            }
            return employee.getBranchId();
        }
        if (legacyBranchId == null || legacyBranchId <= 0) {
            throw new com.example.valueinsoftbackend.ExceptionPack.ApiException(
                    org.springframework.http.HttpStatus.BAD_REQUEST,
                    "PAYROLL_COMPANY_USER_REQUIRED",
                    "An active company user is required");
        }
        return legacyBranchId;
    }

    private long longValue(Object value) {
        return Long.parseLong(String.valueOf(value));
    }

    private BigDecimal decimalValue(Object value) {
        return new BigDecimal(String.valueOf(value));
    }

    private String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private String row(String label, String value) {
        return "<tr><th>" + escape(label) + "</th><td>" + escape(value) + "</td></tr>";
    }

    private String escape(String value) {
        return value == null ? "" : value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private byte[] renderPdf(String html) {
        try (ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
            PdfRendererBuilder builder = new PdfRendererBuilder();
            builder.withHtmlContent(html, null);
            builder.toStream(outputStream);
            builder.run();
            return outputStream.toByteArray();
        } catch (Exception exception) {
            log.error("Payslip PDF rendering failed", exception);
            throw new com.example.valueinsoftbackend.ExceptionPack.ApiException(
                    org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR,
                    "PAYROLL_PAYSLIP_RENDER_FAILED",
                    "Unable to render payslip PDF");
        }
    }
}
