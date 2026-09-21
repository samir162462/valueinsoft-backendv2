package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.AbstractIntegrationTest;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.SecurityPack.LoginAttemptService;
import com.example.valueinsoftbackend.SecurityPack.MyUserDetailsServices;
import com.example.valueinsoftbackend.util.JwtUtil;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Covers the parts of /authenticate that `LoginRateLimitIntegrationTest` does not.
 *
 * That test already proves the throttle engages (401 until the threshold, then 429
 * LOGIN_RATE_LIMITED). What was untested is everything around it: that a successful login
 * actually issues a token in the shape clients parse, that success clears the failure
 * counter, and that the client IP is taken from X-Forwarded-For.
 *
 * The IP case is the one with teeth. Every deployment behind a proxy or load balancer sees
 * the same `remoteAddr` for all traffic, so if `resolveClientIp` ever regressed to using it,
 * one attacker's failures would lock out every user sharing that hop — a self-inflicted
 * denial of service that no unit test of the limiter itself would catch.
 */
class AuthenticateControllerTest extends AbstractIntegrationTest {

    @MockitoBean
    private AuthenticationManager authenticationManager;

    @MockitoBean
    private MyUserDetailsServices myUserDetailsServices;

    @MockitoBean
    private JwtUtil jwtUtil;

    @MockitoBean
    private LoginAttemptService loginAttemptService;

    /**
     * The controller splits `getUsername()` on " : " and returns the halves as username and
     * role, so the principal has to carry both for the response to be well-formed.
     */
    private UserDetails principal() {
        return new com.example.valueinsoftbackend.SecurityPack.AccountUserDetails(new com.example.valueinsoftbackend.Model.User(5, "cashier_one", "hashed", "x@example.test", "First", "Last", "123", "Cashier", 0, 0, null), List.of());
    }

    private static String body(String username, String password) {
        return """
                { "username": "%s", "password": "%s" }
                """.formatted(username, password);
    }

    @Test
    void issuesATokenAndSplitsThePrincipalIntoUsernameAndRole() throws Exception {
        when(authenticationManager.authenticate(any())).thenReturn(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(principal(), null, List.of()));
        when(jwtUtil.generateToken(any())).thenReturn("signed.jwt.value");
        when(myUserDetailsServices.isPasswordResetRequired(eq("cashier_one"))).thenReturn(false);

        mockMvc.perform(MockMvcRequestBuilders.post("/authenticate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("cashier_one", "correct-password")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jwt").value("signed.jwt.value"))
                .andExpect(jsonPath("$.username").value("cashier_one"))
                .andExpect(jsonPath("$.role").value("Cashier"))
                .andExpect(jsonPath("$.passwordResetRequired").value(false));
    }

    @Test
    void surfacesThePasswordResetFlagSoClientsCanForceAChange() throws Exception {
        when(authenticationManager.authenticate(any())).thenReturn(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(principal(), null, List.of()));
        when(jwtUtil.generateToken(any())).thenReturn("signed.jwt.value");
                var resetUser = new com.example.valueinsoftbackend.Model.User(5, "cashier_one", "hashed", "x@example.test", "First", "Last", "123", "Cashier", 0, 0, null, true);
        when(authenticationManager.authenticate(any())).thenReturn(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(new com.example.valueinsoftbackend.SecurityPack.AccountUserDetails(resetUser, List.of()), null, List.of()));

        mockMvc.perform(MockMvcRequestBuilders.post("/authenticate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("cashier_one", "correct-password")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passwordResetRequired").value(true));
    }

    @Test
    void clearsTheFailureCounterOnSuccess() throws Exception {
        when(authenticationManager.authenticate(any())).thenReturn(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(principal(), null, List.of()));
        when(jwtUtil.generateToken(any())).thenReturn("signed.jwt.value");

        mockMvc.perform(MockMvcRequestBuilders.post("/authenticate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("cashier_one", "correct-password")))
                .andExpect(status().isOk());

        // Without this, a user who mistyped four times and then succeeded would stay one
        // failure away from lockout for the rest of the window.
        verify(loginAttemptService).reset(eq("cashier_one"), anyString());
        verify(loginAttemptService, never()).recordFailure(anyString(), anyString());
    }

    @Test
    void recordsAFailureWhenCredentialsAreRejected() throws Exception {
        when(authenticationManager.authenticate(any()))
                .thenThrow(new BadCredentialsException("Bad credentials"));

        mockMvc.perform(MockMvcRequestBuilders.post("/authenticate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("cashier_one", "wrong-password")))
                .andExpect(status().isUnauthorized());

        verify(loginAttemptService).recordFailure(eq("cashier_one"), anyString());
        verify(loginAttemptService, never()).reset(anyString(), anyString());
        // A rejected login must not mint anything.
        verify(jwtUtil, never()).generateToken(any());
    }

    @Test
    void checksTheLockoutBeforeAttemptingAuthentication() throws Exception {
        doThrow(new ApiException(HttpStatus.TOO_MANY_REQUESTS, "LOGIN_RATE_LIMITED", "Too many attempts"))
                .when(loginAttemptService).assertNotLocked(anyString(), anyString());

        mockMvc.perform(MockMvcRequestBuilders.post("/authenticate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("cashier_one", "any-password")))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("LOGIN_RATE_LIMITED"));

        // Ordering is the security property: a locked identity must not reach the
        // authentication manager at all, or the lockout becomes a rate limit on responses
        // rather than on password guesses.
        verify(authenticationManager, never()).authenticate(any());
    }

    @Test
    void takesTheClientIpFromTheFirstForwardedForEntry() throws Exception {
        when(authenticationManager.authenticate(any())).thenReturn(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(principal(), null, List.of()));
        when(jwtUtil.generateToken(any())).thenReturn("signed.jwt.value");

        mockMvc.perform(MockMvcRequestBuilders.post("/authenticate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Forwarded-For", "203.0.113.7, 70.41.3.18, 150.172.238.178")
                        .content(body("cashier_one", "correct-password")))
                .andExpect(status().isOk());

        // The originating client is the first entry; the rest are proxy hops. Locking on a
        // hop address would punish everyone behind it.
        verify(loginAttemptService).assertNotLocked(eq("cashier_one"), eq("203.0.113.7"));
    }

    @Test
    void fallsBackToTheRemoteAddressWhenNotProxied() throws Exception {
        when(authenticationManager.authenticate(any())).thenReturn(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(principal(), null, List.of()));
        when(jwtUtil.generateToken(any())).thenReturn("signed.jwt.value");

        mockMvc.perform(MockMvcRequestBuilders.post("/authenticate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("cashier_one", "correct-password")))
                .andExpect(status().isOk());

        // MockMvc's default remote address.
        verify(loginAttemptService).assertNotLocked(eq("cashier_one"), eq("127.0.0.1"));
    }

    @Test
    void ignoresABlankForwardedForHeader() throws Exception {
        when(authenticationManager.authenticate(any())).thenReturn(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(principal(), null, List.of()));
        when(jwtUtil.generateToken(any())).thenReturn("signed.jwt.value");

        mockMvc.perform(MockMvcRequestBuilders.post("/authenticate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Forwarded-For", "   ")
                        .content(body("cashier_one", "correct-password")))
                .andExpect(status().isOk());

        // A blank header must not become a blank lockout key, which would bucket every
        // unproxied caller together.
        verify(loginAttemptService).assertNotLocked(eq("cashier_one"), eq("127.0.0.1"));
    }

    @Test
    void rejectsABlankUsernameBeforeTouchingTheLimiter() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.post("/authenticate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("", "some-password")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        verify(loginAttemptService, never()).assertNotLocked(anyString(), anyString());
        verify(authenticationManager, never()).authenticate(any());
    }

    @Test
    void rejectsABlankPassword() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.post("/authenticate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("cashier_one", "")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        verify(authenticationManager, never()).authenticate(any());
    }
    @Test void issuesFromTheAuthenticatedSnapshotWithoutReloadingNewerCredentials() throws Exception {
        UserDetails authenticatedSnapshot = principal();
        when(authenticationManager.authenticate(any())).thenReturn(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(authenticatedSnapshot, null, List.of()));
        when(jwtUtil.generateToken(authenticatedSnapshot)).thenReturn("snapshot.jwt");
        mockMvc.perform(MockMvcRequestBuilders.post("/authenticate").contentType(MediaType.APPLICATION_JSON)
                .content(body("cashier_one", "correct-password")))
                .andExpect(status().isOk()).andExpect(jsonPath("jwt").value("snapshot.jwt"));
        verify(jwtUtil).generateToken(authenticatedSnapshot);
        verify(myUserDetailsServices, never()).loadUserByUsername(anyString());
    }}
