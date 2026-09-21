package com.example.valueinsoftbackend.company;

import com.example.valueinsoftbackend.AbstractIntegrationTest;
import com.example.valueinsoftbackend.DatabaseRequests.DbCompany;
import com.example.valueinsoftbackend.DatabaseRequests.DbUsers;
import com.example.valueinsoftbackend.Model.Company;
import com.example.valueinsoftbackend.Model.Response.BranchCreationResponse;
import com.example.valueinsoftbackend.Model.User;
import com.example.valueinsoftbackend.Service.BusinessPackageCatalogService;
import com.example.valueinsoftbackend.Service.branch.BranchService;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.sql.Timestamp;
import java.util.ArrayList;

import static org.hamcrest.Matchers.hasItem;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CompanyCreationIntegrationTest extends AbstractIntegrationTest {
    @org.springframework.beans.factory.annotation.Autowired
    private com.example.valueinsoftbackend.util.JwtUtil jwtUtil;

    @MockitoBean
    private DbCompany dbCompany;

    @MockitoBean
    private DbUsers dbUsers;

    @MockitoBean
    private BranchService branchService;

    @MockitoBean
    private BusinessPackageCatalogService businessPackageCatalogService;

    @Test
    void shouldCreateCompanyWithNewOwnerUserAndBranch() throws Exception {
        User owner = user(501, "owner_user", "owner@example.com");
        Company company = company(1074, "ValueINSoft");
        when(dbUsers.checkExistUsername(eq("owner_user"))).thenReturn(false);
        when(dbUsers.checkExistingEmail(eq("owner@example.com"))).thenReturn(false);
        when(dbUsers.getUser(eq("owner_user"))).thenReturn(owner);
        when(dbCompany.ownerHasCompany(eq(501))).thenReturn(false);
        when(dbCompany.createCompany(eq("ValueINSoft"), eq("pro"), eq(2500), eq(501), eq("logo.png"), eq("EGP")))
                .thenReturn(1074);
        when(dbCompany.createCompanySchema(eq(1074))).thenReturn(true);
        when(dbCompany.finalizeCompanyProvisioning(eq(1074))).thenReturn(true);
        when(businessPackageCatalogService.resolveBusinessPackageId(eq("retail"))).thenReturn("retail");
        // CompanyService calls createFirstBranch, not createBranch. The old stub left the
        // real call unstubbed, so the @MockitoBean returned null and the service NPE'd
        // dereferencing it — a 500 that looked like a production bug but was a stale test.
        when(branchService.createFirstBranch(eq(1074), eq("Main Branch"), eq("Egypt"), eq("owner_user")))
                .thenReturn(new BranchCreationResponse(1095, true, false, "ACTIVE", "First branch provisioned"));
        when(dbCompany.getCompanyById(eq(1074))).thenReturn(company);

        mockMvc.perform(MockMvcRequestBuilders.post("/Company/saveCompany")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(newOwnerPayload()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.companyId").value(1074))
                .andExpect(jsonPath("$.companyName").value("ValueINSoft"))
                .andExpect(jsonPath("$.currency").value("EGP"));

        verify(dbUsers).addUser(
                "owner_user",
                "securePassword",
                "owner@example.com",
                "Owner",
                "Owner",
                "User",
                1,
                "01000000000",
                0,
                null
        );
        verify(dbUsers).updateRole("public", 501, "Owner");
        verify(businessPackageCatalogService).bootstrapTenantForNewCompany(1074, "pro", "retail", "pro", 501);
        verify(dbUsers).updateUserBranch("owner_user", 1095);
        verify(dbCompany).finalizeCompanyProvisioning(1074);
        // billingRequired=false, so onboarding completes rather than parking the tenant.
        verify(businessPackageCatalogService).completeTenantOnboardingAfterBilling(1074, 1095);
    }

    @Test
    @org.springframework.security.test.context.support.WithMockUser(username = "existing_owner : Client")
    void shouldCreateCompanyForExistingOwnerAndLegacyBranchMajor() throws Exception {
        User owner = user(502, "existing_owner", "existing@example.com");
        when(dbUsers.getUserForUpdate(eq("existing_owner"))).thenReturn(owner);
        when(dbCompany.ownerHasCompany(eq(502))).thenReturn(false);
        when(dbCompany.createCompany(eq("Legacy Company"), eq("basic"), eq(0), eq(502), eq(null), eq("USD")))
                .thenReturn(2074);
        when(dbCompany.createCompanySchema(eq(2074))).thenReturn(true);
        when(dbCompany.finalizeCompanyProvisioning(eq(2074))).thenReturn(true);
        when(businessPackageCatalogService.mapLegacyBranchMajorToBusinessPackage(eq("mobile"))).thenReturn("mobile-retail");
        when(branchService.createFirstBranch(eq(2074), eq("Main Branch"), eq("Egypt"), eq("existing_owner")))
                .thenReturn(new BranchCreationResponse(2095, true, false, "ACTIVE", "First branch provisioned"));
        when(dbCompany.getCompanyById(eq(2074))).thenReturn(company(2074, "Legacy Company"));

        mockMvc.perform(MockMvcRequestBuilders.post("/Company/saveCompany")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(existingOwnerPayload()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.companyId").value(2074))
                .andExpect(jsonPath("$.companyName").value("Legacy Company"));

        verify(dbUsers).updateRole("public", 502, "Owner");
        // The point of this test: a legacy `branchMajor` still resolves to a business
        // package when no explicit `businessPackage` is supplied.
        verify(businessPackageCatalogService).bootstrapTenantForNewCompany(2074, "basic", "mobile-retail", "basic", 502);
        // Every company now gets a first branch. The previous version of this test asserted
        // the opposite — it used a two-character branch name ("No") as an opt-out sentinel,
        // which the service no longer honours; short names are now rejected outright.
        verify(dbUsers).updateUserBranch("existing_owner", 2095);
        verify(dbCompany).finalizeCompanyProvisioning(2074);
    }

    @Test
    @org.springframework.security.test.context.support.WithMockUser(username = "short_branch_owner : Client")
    void shouldRejectBranchNameShorterThanThreeCharacters() throws Exception {
        User owner = user(504, "short_branch_owner", "short@example.com");
        when(dbUsers.getUserForUpdate(eq("short_branch_owner"))).thenReturn(owner);
        when(dbCompany.ownerHasCompany(eq(504))).thenReturn(false);
        when(dbCompany.createCompany(eq("Short Branch Co"), eq("basic"), eq(0), eq(504), eq(null), eq("USD")))
                .thenReturn(3074);
        when(dbCompany.createCompanySchema(eq(3074))).thenReturn(true);
        when(businessPackageCatalogService.mapLegacyBranchMajorToBusinessPackage(eq("mobile"))).thenReturn("mobile-retail");

        String payload = """
                {
                  "companyName": " Short Branch Co ",
                  "branchName": "No",
                  "plan": " basic ",
                  "establishPrice": 0,
                  "ownerName": "Short Owner",
                  "ownerEmail": "short@example.com",
                  "currency": " USD ",
                  "branchMajor": "mobile"
                }
                """;

        mockMvc.perform(MockMvcRequestBuilders.post("/Company/saveCompany")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BRANCH_NAME_INVALID"));

        verify(branchService, never()).createFirstBranch(anyInt(), anyString(), anyString(), anyString());
        verify(dbUsers, never()).updateUserBranch(anyString(), anyInt());
        // The rejection lands after the company row and schema already exist, so the
        // transaction has to roll them back. Worth knowing if that ever stops being true.
        verify(dbCompany, never()).finalizeCompanyProvisioning(anyInt());
    }

    @Test
    void shouldRejectInvalidCreateCompanyPayloadBeforeServiceWork() throws Exception {
        String payload = """
                {
                  "companyName": "",
                  "branchName": "Main Branch",
                  "plan": "pro",
                  "ownerName": "Owner User",
                  "ownerEmail": "not-an-email",
                  "currency": "",
                  "ownerUser": {
                    "userName": "owner_user",
                    "password": "123",
                    "email": "bad-email",
                    "firstName": "Owner",
                    "lastName": "User",
                    "phone": "01000000000",
                    "gender": 1
                  }
                }
                """;

        mockMvc.perform(MockMvcRequestBuilders.post("/Company/saveCompany")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details", hasItem("companyName: companyName is required")))
                .andExpect(jsonPath("$.details", hasItem("currency: currency is required")))
                .andExpect(jsonPath("$.details", hasItem("ownerEmail: ownerEmail must be valid")))
                .andExpect(jsonPath("$.details", hasItem("ownerUser.email: ownerUser.email must be valid")))
                .andExpect(jsonPath("$.details", hasItem("ownerUser.password: ownerUser.password must be between 6 and 100 characters")));

        verify(dbCompany, never()).createCompany(anyString(), anyString(), anyInt(), anyInt(), any(), anyString());
    }

    @Test
    void shouldRejectDuplicateOwnerUsername() throws Exception {
        when(dbUsers.checkExistUsername(eq("owner_user"))).thenReturn(true);

        mockMvc.perform(MockMvcRequestBuilders.post("/Company/saveCompany")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(newOwnerPayload()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OWNER_USERNAME_EXISTS"))
                .andExpect(jsonPath("$.message").value("The owner username already exists"));

        verify(dbCompany, never()).createCompany(anyString(), anyString(), anyInt(), anyInt(), any(), anyString());
    }

    @Test
    @org.springframework.security.test.context.support.WithMockUser(username = "existing_owner : Client")
    void shouldRejectOwnerThatAlreadyHasCompany() throws Exception {
        User owner = user(503, "existing_owner", "existing@example.com");
        when(dbUsers.getUserForUpdate(eq("existing_owner"))).thenReturn(owner);
        when(dbCompany.ownerHasCompany(eq(503))).thenReturn(true);

        mockMvc.perform(MockMvcRequestBuilders.post("/Company/saveCompany")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(existingOwnerPayload()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OWNER_ALREADY_HAS_COMPANY"))
                .andExpect(jsonPath("$.message").value("The Owner already has Company!"));

        verify(dbCompany, never()).createCompany(anyString(), anyString(), anyInt(), anyInt(), any(), anyString());
        verify(businessPackageCatalogService, never()).bootstrapTenantForNewCompany(anyInt(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void anonymousExistingOwnerCannotBePromoted() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.post("/Company/saveCompany")
                .contentType(MediaType.APPLICATION_JSON).content(existingOwnerPayload()))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("OWNER_AUTHENTICATION_REQUIRED"));
        org.mockito.Mockito.verifyNoInteractions(dbUsers, dbCompany, branchService, businessPackageCatalogService);
    }

    @Test
    @org.springframework.security.test.context.support.WithMockUser(username = "attacker : Client")
    void anotherAuthenticatedAccountCannotPromoteTheNamedOwner() throws Exception {
        when(dbUsers.getUserForUpdate("attacker")).thenReturn(user(800, "attacker", "attacker@example.com"));
        mockMvc.perform(MockMvcRequestBuilders.post("/Company/saveCompany")
                .contentType(MediaType.APPLICATION_JSON).content(existingOwnerPayload()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("OWNER_IDENTITY_MISMATCH"));
        org.mockito.Mockito.verifyNoInteractions(dbCompany, branchService, businessPackageCatalogService);
        verify(dbUsers, never()).updateRole(anyString(), anyInt(), anyString());
        verify(dbUsers, never()).updateUserBranch(anyString(), anyInt());
    }
    @Test
    void realBearerAuthenticationStillCannotSelectAnotherAccount() throws Exception {
        User attacker = user(800, "attacker", "attacker@example.com");
        when(dbUsers.getUserForAuthentication("attacker")).thenReturn(attacker);
        when(dbUsers.getUserForUpdate("attacker")).thenReturn(attacker);
        var details = new com.example.valueinsoftbackend.SecurityPack.AccountUserDetails(attacker, java.util.List.of());
        String token = jwtUtil.generateToken(details);
        mockMvc.perform(MockMvcRequestBuilders.post("/Company/saveCompany")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(existingOwnerPayload()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("OWNER_IDENTITY_MISMATCH"));
        org.mockito.Mockito.verifyNoInteractions(dbCompany, branchService, businessPackageCatalogService);
    }
    private String newOwnerPayload() {
        return """
                {
                  "companyName": " ValueINSoft ",
                  "branchName": " Main Branch ",
                  "plan": " pro ",
                  "EstablishPrice": 2500,
                  "ownerName": "Owner User",
                  "ownerEmail": "owner@example.com",
                  "currency": " EGP ",
                  "comImg": " logo.png ",
                  "businessPackage": "retail",
                  "ownerUser": {
                    "userName": " owner_user ",
                    "password": "securePassword",
                    "email": "owner@example.com",
                    "firstName": " Owner ",
                    "lastName": " User ",
                    "phone": " 01000000000 ",
                    "gender": 1
                  }
                }
                """;
    }

    private String existingOwnerPayload() {
        return """
                {
                  "companyName": " Legacy Company ",
                  "branchName": " Main Branch ",
                  "plan": " basic ",
                  "establishPrice": 0,
                  "ownerName": "Existing Owner",
                  "ownerEmail": "existing@example.com",
                  "currency": " USD ",
                  "branchMajor": "mobile"
                }
                """;
    }

    private User user(int userId, String userName, String email) {
        return new User(
                userId,
                userName,
                "password",
                email,
                "First",
                "Last",
                "01000000000",
                "User",
                1,
                0,
                Timestamp.valueOf("2026-01-01 00:00:00")
        );
    }

    private Company company(int companyId, String companyName) {
        return new Company(
                companyId,
                companyName,
                Timestamp.valueOf("2026-01-01 00:00:00"),
                "pro",
                2500,
                "EGP",
                "logo.png",
                new ArrayList<>()
        );
    }
}
