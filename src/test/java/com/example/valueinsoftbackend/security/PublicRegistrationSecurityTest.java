package com.example.valueinsoftbackend.security;

import com.example.valueinsoftbackend.Config.*;
import com.example.valueinsoftbackend.Controller.UserController;
import com.example.valueinsoftbackend.Controller.AuthenticateController;
import tools.jackson.databind.json.JsonMapper;
import com.example.valueinsoftbackend.DatabaseRequests.*;
import com.example.valueinsoftbackend.ExceptionPack.GlobalExceptionHandler;
import com.example.valueinsoftbackend.Filters.JwtRequestFilter;
import com.example.valueinsoftbackend.Model.*;
import com.example.valueinsoftbackend.SecurityPack.*;
import com.example.valueinsoftbackend.Service.*;
import com.example.valueinsoftbackend.Service.security.*;
import com.example.valueinsoftbackend.util.JwtUtil;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;



import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real MVC/security/JWT/tenant resolver; repository fixtures are isolated in memory. */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = PublicRegistrationSecurityTest.Config.class)
@WebAppConfiguration
@org.springframework.test.context.ActiveProfiles("registration-security-fixture")
class PublicRegistrationSecurityTest {
    @org.springframework.boot.test.context.TestConfiguration
    @Profile("registration-security-fixture")
    @EnableWebMvc
    @Import({SecurityConfiguration.class, MyUserDetailsServices.class, JwtRequestFilter.class,
            JwtUtil.class, JwtProperties.class, CorsProperties.class, UserController.class,
            AuthorizationService.class, AuthenticatedEffectiveConfigurationService.class,
            GlobalExceptionHandler.class, AuthenticateController.class})
    static class Config {
        @Bean LoginAttemptService loginAttempts() { return mock(LoginAttemptService.class); }
        @Bean DbUsers users() { return mock(DbUsers.class); }
        @Bean DbCompany companies() { return mock(DbCompany.class); }
        @Bean EffectiveConfigurationService configuration() { return mock(EffectiveConfigurationService.class); }
        @Bean UserPerformanceService performance() { return mock(UserPerformanceService.class); }
        @Bean PasswordEncoder encoder() { return new BCryptPasswordEncoder(4); }
    }
    @Autowired WebApplicationContext context;
    @Autowired DbUsers users;
    @Autowired DbCompany companies;
    @Autowired EffectiveConfigurationService configuration;
    @Autowired PasswordEncoder encoder;


    MockMvc mvc;
    Map<String, User> accounts;

    @BeforeEach void setup() {
        reset(users, companies, configuration);
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        accounts = new HashMap<>();
        when(users.getUser(anyString())).thenAnswer(i -> accounts.get(i.getArgument(0)));
        when(users.getUserForAuthentication(anyString())).thenAnswer(i -> accounts.get(i.getArgument(0)));
        when(users.addUser(anyString(), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyInt(), anyString(), anyInt(), nullable(String.class))).thenAnswer(i -> {
            User user = new User(99, i.getArgument(0), encoder.encode(i.getArgument(1)),
                    i.getArgument(2), i.getArgument(4), i.getArgument(5), i.getArgument(7),
                    i.getArgument(3), i.getArgument(6), i.getArgument(8), null);
            accounts.put(user.getUserName(), user);
            return "Created";
        });
        Company a = company(100, 1, 11);
        Company b = company(200, 2, 22);
        when(companies.getCompanyById(100)).thenReturn(a);
        when(companies.getCompanyById(200)).thenReturn(b);
        when(companies.getCompanyAndBranchesByUserName(anyString())).thenAnswer(i -> {
            User u = accounts.get(i.getArgument(0));
            return u == null ? null : u.getBranchId() == 11 ? a : u.getBranchId() == 22 ? b : null;
        });
        when(configuration.getEffectiveCapabilities(anyInt(), anyInt(), nullable(Integer.class)))
                .thenReturn(new ArrayList<>());
        when(users.getAllUsers(anyInt())).thenReturn(new ArrayList<>());
    }
    Company company(int id, int owner, int branch) {
        Company c = new Company(id, "Test", null, "Test", 0, "USD", null,
                new ArrayList<>(List.of(new Branch(branch, id, "Test", "Test", null))));
        c.setOwnerId(owner);
        return c;
    }
    void account(String name, int id, String role, int branch) {
        accounts.put(name, new User(id, name, encoder.encode("test-password"), name + "@example.test",
                "First", "Last", "123", role, 0, branch, null));
    }
    String token(String name) throws Exception {
        String body = mvc.perform(post("/authenticate").contentType("application/json")
                .content("{\"username\":\"" + name + "\",\"password\":\"test-password\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return "Bearer " + JsonMapper.builder().build().readTree(body).get("jwt").asString();
    }
    String signup(String fields) {
        return "{\"userName\":\"newbie\",\"userPassword\":\"test-password\",\"email\":\"newbie@example.test\","
                + "\"firstName\":\"First\",\"lastName\":\"Last\",\"userPhone\":\"123\"" + fields + "}";
    }
    @Test
    void shortPasswordNeverReachesPersistence() throws Exception {
        mvc.perform(post("/users/saveNewUser").contentType("application/json")
                .content(signup("").replace("test-password", "1234567")))
                .andExpect(status().isBadRequest());
        verify(users, never()).addUser(anyString(), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyInt(), anyString(), anyInt(), nullable(String.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {",\"userRole\":\"Owner\"", ",\"role\":\"Owner\"",
            ",\"userRole\":\"Admin\"", ",\"branchId\":11", ",\"branchId\":22", ",\"branchId\":-1"})
    void publicSignupRejectsPrivilegeAndMembershipInjection(String fields) throws Exception {
        mvc.perform(post("/users/saveNewUser").contentType("application/json").content(signup(fields)))
                .andExpect(status().isBadRequest());
        verify(users, never()).addUser(anyString(), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyInt(), anyString(), anyInt(), nullable(String.class));
    }
    @ParameterizedTest
    @ValueSource(strings = {"", ",\"userRole\":\"Client\",\"branchId\":\"0\",\"gender\":\"0\""})
    void safeSignupCanAuthenticateButCannotReadEitherTenant(String fields) throws Exception {
        mvc.perform(post("/users/saveNewUser").contentType("application/json").content(signup(fields)))
                .andExpect(status().isCreated());
        verify(users).addUser("newbie", "test-password", "newbie@example.test", "Client", "First", "Last", 0, "123", 0, null);
        String bearer = token("newbie");
        for (String path : List.of("/users/100/11/getAllUsers", "/users/200/22/getAllUsers")) {
            mvc.perform(get(path).header("Authorization", bearer)).andExpect(status().isForbidden())
                    .andExpect(jsonPath("code").value("TENANT_ACCESS_DENIED"));
        }
    }
    @Test void publicSignupCannotBecomeAnExistingTenantOwner() throws Exception {
        var result = mvc.perform(post("/users/saveNewUser").contentType("application/json")
                .content(signup(",\"userRole\":\"Owner\",\"branchId\":11,\"gender\":0"))).andReturn();
        if (result.getResponse().getStatus() == 201) {
            // Reaches the full exploit chain on the vulnerable baseline.
            mvc.perform(get("/users/100/11/getAllUsers").header("Authorization", token("newbie")))
                    .andExpect(status().isForbidden());
        } else {
            org.junit.jupiter.api.Assertions.assertEquals(400, result.getResponse().getStatus());
        }
    }
    @Test void userResponsesNeverContainCredentials() throws Exception {
        account("owner", 1, "Client", 11);
        User owner = accounts.get("owner");
        when(users.getUserDetails("owner")).thenReturn(owner);
        when(users.getAllUsers(11)).thenReturn(new ArrayList<>(List.of(owner)));
        when(users.searchUsersByName("owner", 11)).thenReturn(new ArrayList<>(List.of(owner)));
        when(configuration.getEffectiveCapabilities(anyInt(), anyInt(), nullable(Integer.class)))
                .thenReturn(new ArrayList<>(List.of(new com.example.valueinsoftbackend.Model.Configuration.ResolvedCapabilityConfig(
                        "profile.self.read", "allow", "self", null, "role_grant", "Client", 1L, null))));
        String bearer = token("owner");
        for (String path : List.of("/users/getUser?id=owner", "/users/getUserDetails/owner",
                "/users/100/11/getAllUsers", "/users/100/11/searchUsers/owner")) {
            String body = mvc.perform(get(path).header("Authorization", bearer)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            org.junit.jupiter.api.Assertions.assertFalse(body.contains("userPassword"), body);
            org.junit.jupiter.api.Assertions.assertFalse(body.contains(owner.getUserPassword()));
            org.junit.jupiter.api.Assertions.assertTrue(body.contains("passwordResetRequired"));
        }
    }

    @Test void databaseErrorsDoNotExposeCredentialBearingRows() throws Exception {
        account("owner", 1, "Client", 11);
        String hash = accounts.get("owner").getUserPassword();
        when(users.getAllUsers(11)).thenThrow(new org.springframework.dao.DataIntegrityViolationException("Failing row contains " + hash));
        String body = mvc.perform(get("/users/100/11/getAllUsers").header("Authorization", token("owner")))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
        org.junit.jupiter.api.Assertions.assertFalse(body.contains(hash));
        org.junit.jupiter.api.Assertions.assertFalse(body.contains("Failing row"));
    }
    @Test void nestedUserSerializationAlsoExcludesCredentials() {
        account("nested", 10, "Client", 0);
        User user = accounts.get("nested");
        String jackson = JsonMapper.builder().build().writeValueAsString(Map.of("users", List.of(user)));
        String gson = new com.google.gson.Gson().toJson(Map.of("users", List.of(user)));
        for (String body : List.of(jackson, gson)) {
            org.junit.jupiter.api.Assertions.assertFalse(body.contains("userPassword"));
            org.junit.jupiter.api.Assertions.assertFalse(body.contains(user.getUserPassword()));
        }
        org.junit.jupiter.api.Assertions.assertTrue(encoder.matches("test-password", user.getUserPassword()));
    }
    @Test void forgedOwnerLabelDoesNotGrantOwnerAccess() throws Exception {
        account("forged", 99, "Owner", 11);
        mvc.perform(get("/users/100/11/getAllUsers").header("Authorization", token("forged")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("code").value("CAPABILITY_DENIED"));
    }
    @Test void recordedOwnerWorksWithoutOwnerLabelAndCannotCrossTenantOrBranch() throws Exception {
        account("owner", 1, "Client", 11);
        String bearer = token("owner");
        mvc.perform(get("/users/100/11/getAllUsers").header("Authorization", bearer)).andExpect(status().isOk());
        mvc.perform(get("/users/200/22/getAllUsers").header("Authorization", bearer))
                .andExpect(status().isForbidden()).andExpect(jsonPath("code").value("TENANT_ACCESS_DENIED"));
        mvc.perform(get("/users/100/22/getAllUsers").header("Authorization", bearer))
                .andExpect(status().isForbidden()).andExpect(jsonPath("code").value("BRANCH_ACCESS_DENIED"));
    }
    @Test void tenantStaffCreationRequiresAuthenticationAndAuthorizedBranch() throws Exception {
        String staff = signup(",\"userRole\":\"Cashier\",\"branchId\":11");
        mvc.perform(post("/users/saveUser").contentType("application/json").content(staff)).andExpect(status().isUnauthorized());
        account("owner", 1, "Owner", 11);
        String bearer = token("owner");
        mvc.perform(post("/users/saveUser").header("Authorization", bearer).contentType("application/json")
                .content(signup(",\"userRole\":\"Cashier\",\"branchId\":22"))).andExpect(status().isForbidden());
        mvc.perform(post("/users/saveUser").header("Authorization", bearer).contentType("application/json").content(staff))
                .andExpect(status().isAccepted());
        verify(users).setPasswordResetRequired("newbie", true);
    }
    @Test void forcedResetBlocksBusinessAndPublicSignupButAllowsOwnRecoveryWithoutTenant() throws Exception {
        account("resetclient", 70, "Client", 0);
        User user = accounts.get("resetclient");
        String oldToken = token("resetclient");
        user.setPasswordResetRequired(true);
        user.setCredentialVersion(1);
        mvc.perform(get("/users/100/11/getAllUsers").header("Authorization", oldToken))
                .andExpect(status().isUnauthorized());
        String recoveryToken = token("resetclient");
        mvc.perform(get("/users/100/11/getAllUsers").header("Authorization", recoveryToken))
                .andExpect(status().isForbidden()).andExpect(jsonPath("code").value("PASSWORD_RESET_REQUIRED"));
        mvc.perform(post("/users/saveNewUser").header("Authorization", recoveryToken)
                .contentType("application/json").content(signup("")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("code").value("PASSWORD_RESET_REQUIRED"));
        mvc.perform(put("/users/resetPassword/other").header("Authorization", recoveryToken)
                .contentType("application/json").content("{\"oldPassword\":\"test-password\",\"password\":\"new-password\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("code").value("SELF_ACCESS_REQUIRED"));
        verify(users, never()).updateUserPassword(eq("other"), anyString(), anyString());
        when(users.updateUserPassword("resetclient", "test-password", "new-password")).thenAnswer(i -> {
            user.setUserPassword(encoder.encode("new-password"));
            user.setCredentialVersion(2);
            user.setPasswordResetRequired(false);
            return "Changed";
        });
        mvc.perform(put("/users/resetPassword/resetclient").header("Authorization", recoveryToken)
                .contentType("application/json").content("{\"oldPassword\":\"test-password\",\"password\":\"new-password\"}"))
                .andExpect(status().isAccepted());
        mvc.perform(get("/users/100/11/getAllUsers").header("Authorization", recoveryToken))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/authenticate").contentType("application/json")
                .content("{\"username\":\"resetclient\",\"password\":\"new-password\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("passwordResetRequired").value(false));
    }}


