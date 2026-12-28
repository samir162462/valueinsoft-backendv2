package com.example.valueinsoftbackend.security;

import com.example.valueinsoftbackend.AbstractPostgresIntegrationTest;
import com.example.valueinsoftbackend.DatabaseRequests.DbUsers;
import com.example.valueinsoftbackend.Service.EffectiveConfigurationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.json.JsonMapper;
import java.util.ArrayList;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Full application, real repositories and Flyway on two disposable PostgreSQL tenants. */
@TestPropertySource(properties = "spring.flyway.locations=classpath:db/migration,classpath:db/phase1-fixture")
class PublicRegistrationPostgresTest extends AbstractPostgresIntegrationTest {
    @Autowired DbUsers users;
    // Empty grants isolate recorded ownership from separately assigned capabilities.
    @MockitoBean EffectiveConfigurationService configuration;

    @BeforeEach void noGrants() {
        when(configuration.getEffectiveCapabilities(anyInt(), anyInt(), nullable(Integer.class)))
                .thenReturn(new ArrayList<>());
    }
    String token(String name) throws Exception {
        String body = mockMvc.perform(post("/authenticate").contentType("application/json")
                .content("{\"username\":\"" + name + "\",\"password\":\"phase1-test-password\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return "Bearer " + JsonMapper.builder().build().readTree(body).get("jwt").asString();
    }
    String signup(String name, String role, int branch) {
        return "{\"userName\":\"" + name + "\",\"userPassword\":\"phase1-test-password\","
                + "\"email\":\"" + name + "@example.test\",\"firstName\":\"First\",\"lastName\":\"Last\","
                + "\"userPhone\":\"123\",\"gender\":0,\"userRole\":\"" + role + "\",\"branchId\":" + branch + "}";
    }
    @Test void rejectedInjectionsNeverPersist() throws Exception {
        for (String[] attack : new String[][]{{"p1badowner", "Owner", "0"}, {"p1badbranch", "Client", "910021"}}) {
            mockMvc.perform(post("/users/saveNewUser").contentType("application/json")
                    .content(signup(attack[0], attack[1], Integer.parseInt(attack[2])))).andExpect(status().isBadRequest());
            assertFalse(users.checkExistUsername(attack[0]));
        }
    }
    @Test void ordinarySignupPersistsSafeDefaultsAndCannotReadEitherTenant() throws Exception {
        mockMvc.perform(post("/users/saveNewUser").contentType("application/json")
                .content(signup("p1newclient", "Client", 0))).andExpect(status().isCreated());
        assertEquals("Client", users.getUser("p1newclient").getRole());
        assertEquals(0, users.getUser("p1newclient").getBranchId());
        String bearer = token("p1newclient");
        for (String scope : new String[]{"910001/910021", "910002/910022"}) {
            mockMvc.perform(get("/users/" + scope + "/getAllUsers").header("Authorization", bearer))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("code").value("TENANT_ACCESS_DENIED"));
        }
    }
    @Test void recordedOwnersWorkAndForgedOwnerCannotEscalate() throws Exception {
        String a = token("p1ownerA");
        mockMvc.perform(get("/users/910001/910021/getAllUsers").header("Authorization", a)).andExpect(status().isOk());
        mockMvc.perform(get("/users/910002/910022/getAllUsers").header("Authorization", token("p1ownerB"))).andExpect(status().isOk());
        mockMvc.perform(get("/users/910002/910022/getAllUsers").header("Authorization", a))
                .andExpect(status().isForbidden()).andExpect(jsonPath("code").value("TENANT_ACCESS_DENIED"));
        mockMvc.perform(get("/users/910001/910022/getAllUsers").header("Authorization", a))
                .andExpect(status().isForbidden()).andExpect(jsonPath("code").value("BRANCH_ACCESS_DENIED"));
        mockMvc.perform(get("/users/910001/910021/getAllUsers").header("Authorization", token("p1forged")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("code").value("CAPABILITY_DENIED"));
    }
    @Test void registrationAvailabilityIgnoresCaseAndSurroundingSpaces() {
        users.addUser("MixedScopeQA", "test-password", "ScopeQa@example.test", "Client",
                "First", "Last", 0, "123", 0, null);
        assertTrue(users.checkExistUsername(" mixedSCOPEqa "));
        assertTrue(users.checkExistingEmail(" scopeqa@EXAMPLE.TEST "));
    }

    @Test void concurrentSignupCannotCreateDuplicateIdentities() throws Exception {
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var ready = new java.util.concurrent.CountDownLatch(2);
            var start = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.Callable<Boolean> attempt = () -> {
                ready.countDown();
                assertTrue(start.await(10, java.util.concurrent.TimeUnit.SECONDS));
                try {
                    users.addUser("p3concurrent", "test-password", "p3concurrent@example.test", "Client",
                            "First", "Last", 0, "123", 0, null);
                    return true;
                } catch (org.springframework.dao.DataIntegrityViolationException | com.example.valueinsoftbackend.ExceptionPack.ApiException conflict) {
                    return false;
                }
            };
            var first = executor.submit(attempt);
            var second = executor.submit(attempt);
            assertTrue(ready.await(10, java.util.concurrent.TimeUnit.SECONDS));
            start.countDown();
            int successes = (first.get(20, java.util.concurrent.TimeUnit.SECONDS) ? 1 : 0)
                    + (second.get(20, java.util.concurrent.TimeUnit.SECONDS) ? 1 : 0);
            assertEquals(1, successes);
            assertNotNull(users.getUser("p3concurrent"));
        }
    }    @Test void passwordResetRevokesAcrossServiceInstancesAndRecoveryWorksWithoutTenant() throws Exception {
        String name = "f04recovery";
        users.addUser(name, "phase1-test-password", name + "@example.test", "Client", "First", "Last", 0, "123", 0, null);
        var firstInstance = new com.example.valueinsoftbackend.SecurityPack.MyUserDetailsServices(users);
        var secondInstance = new com.example.valueinsoftbackend.SecurityPack.MyUserDetailsServices(users);
        var properties = new com.example.valueinsoftbackend.Config.JwtProperties();
        properties.setSecret("postgres-f04-test-only");
        var jwt = new com.example.valueinsoftbackend.util.JwtUtil(properties);
        String before = jwt.generateToken(firstInstance.loadUserByUsername(name));
        assertEquals(0, users.getUserForAuthentication(name).getCredentialVersion());
        users.adminResetUserPassword(name, 0, "phase1-test-password", true);
        assertFalse(jwt.validateToken(before, secondInstance.loadUserByUsername(name)));
        String recovery = token(name);
        mockMvc.perform(get("/users/910001/910021/getAllUsers").header("Authorization", recovery))
                .andExpect(status().isForbidden()).andExpect(jsonPath("code").value("PASSWORD_RESET_REQUIRED"));
        mockMvc.perform(put("/users/resetPassword/" + name).header("Authorization", recovery)
                .contentType("application/json").content("{\"oldPassword\":\"wrong\",\"password\":\"new-password\"}"))
                .andExpect(status().isConflict());
        assertEquals(1, users.getUserForAuthentication(name).getCredentialVersion());
        mockMvc.perform(put("/users/resetPassword/" + name).header("Authorization", recovery)
                .contentType("application/json").content("{\"oldPassword\":\"phase1-test-password\",\"password\":\"new-password\"}"))
                .andExpect(status().isAccepted());
        assertEquals(2, users.getUserForAuthentication(name).getCredentialVersion());
        assertFalse(users.isPasswordResetRequired(name));
        mockMvc.perform(get("/users/910001/910021/getAllUsers").header("Authorization", recovery))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/authenticate").contentType("application/json")
                .content("{\"username\":\"" + name + "\",\"password\":\"new-password\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("passwordResetRequired").value(false));
    }}
