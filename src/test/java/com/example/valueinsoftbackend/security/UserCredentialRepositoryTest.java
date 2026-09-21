package com.example.valueinsoftbackend.security;

import com.example.valueinsoftbackend.AbstractIntegrationTest;
import com.example.valueinsoftbackend.DatabaseRequests.DbUsers;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;

@Transactional
class UserCredentialRepositoryTest extends AbstractIntegrationTest {
    @Autowired @org.springframework.beans.factory.annotation.Qualifier("dbUsers") DbUsers users;
    @Autowired @org.springframework.beans.factory.annotation.Qualifier("passwordEncoder") PasswordEncoder passwords;

    @Test void publicLookupsExcludeCredentialsWhilePasswordChangesStillVerifyTheOldPassword() {
        String name = "credential" + System.nanoTime();
        users.addUser(name, "original-password", name + "@example.test", "Client", "First", "Last", 0, "123", 0, null);
        assertNull(users.getUser(name).getUserPassword());
        assertNull(users.getUserDetails(name).getUserPassword());
        assertNull(users.getUserByUserNameOrEmail(name).getUserPassword());
        assertTrue(users.getAllUsers(0).stream().allMatch(u -> u.getUserPassword() == null));
        assertTrue(users.searchUsersByName(name, 0).stream().allMatch(u -> u.getUserPassword() == null));
        assertTrue(passwords.matches("original-password", users.getUserForAuthentication(name).getUserPassword()));

        ApiException rejected = assertThrows(ApiException.class,
                () -> users.updateUserPassword(name, "wrong-password", "new-password"));
        assertEquals("PASSWORD_MISMATCH", rejected.getCode());
        users.updateUserPassword(name, "original-password", "new-password");
        assertTrue(passwords.matches("new-password", users.getUserForAuthentication(name).getUserPassword()));
        assertFalse(passwords.matches("original-password", users.getUserForAuthentication(name).getUserPassword()));
        assertNull(users.getUser(name).getUserPassword());
    }
    @Test void credentialWritesInvalidateTokensAndStalePasswordUpgradeCannotOverwriteReset() {
        String name = "version" + System.nanoTime();
        users.addUser(name, "original-password", name + "@example.test", "Client", "First", "Last", 0, "123", 0, null);
        var original = users.getUserForAuthentication(name);
        assertEquals(0, original.getCredentialVersion());
        users.adminResetUserPassword(name, 0, "temporary-password", true);
        var reset = users.getUserForAuthentication(name);
        assertEquals(1, reset.getCredentialVersion());
        assertTrue(reset.isPasswordResetRequired());
        assertThrows(org.springframework.security.authentication.BadCredentialsException.class,
                () -> users.upgradeStoredPassword(name, original.getUserPassword(), original.getCredentialVersion(), passwords.encode("original-password")));
        assertEquals(1, users.getUserForAuthentication(name).getCredentialVersion());
        users.updateUserPassword(name, "temporary-password", "new-password");
        assertEquals(2, users.getUserForAuthentication(name).getCredentialVersion());
        assertFalse(users.getUserForAuthentication(name).isPasswordResetRequired());
        users.setPasswordResetRequired(name, true);
        assertEquals(3, users.getUserForAuthentication(name).getCredentialVersion());
        users.updateRole("public", original.getUserId(), "User");
        assertEquals(4, users.getUserForAuthentication(name).getCredentialVersion());
        users.updateUserBranch(name, 123);
        assertEquals(5, users.getUserForAuthentication(name).getCredentialVersion());
    }    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Test void resetBetweenPasswordVerificationAndWriteCannotBeOverwritten() {
        String name = "race" + System.nanoTime();
        users.addUser(name, "original-password", name + "@example.test", "Client", "First", "Last", 0, "123", 0, null);
        PasswordEncoder interleaved = org.mockito.Mockito.mock(PasswordEncoder.class);
        org.mockito.Mockito.when(interleaved.matches(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(i -> {
                    users.adminResetUserPassword(name, 0, "admin-password", true);
                    return true;
                });
        org.mockito.Mockito.when(interleaved.encode("attacker-password")).thenReturn(passwords.encode("attacker-password"));
        var staleWriter = new DbUsers(jdbc, interleaved);
        var failure = assertThrows(ApiException.class, () -> staleWriter.updateUserPassword(name, "original-password", "attacker-password"));
        assertEquals("CREDENTIALS_CHANGED", failure.getCode());
        var current = users.getUserForAuthentication(name);
        assertTrue(passwords.matches("admin-password", current.getUserPassword()));
        assertTrue(current.isPasswordResetRequired());
        assertEquals(1, current.getCredentialVersion());
    }}
