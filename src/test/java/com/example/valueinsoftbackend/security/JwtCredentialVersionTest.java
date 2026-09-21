package com.example.valueinsoftbackend.security;

import com.example.valueinsoftbackend.Config.JwtProperties;
import com.example.valueinsoftbackend.Model.User;
import com.example.valueinsoftbackend.SecurityPack.AccountUserDetails;
import com.example.valueinsoftbackend.util.JwtUtil;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Date;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class JwtCredentialVersionTest {
    private JwtProperties properties() {
        var properties = new JwtProperties();
        properties.setSecret("test-only-f04-signing-secret");
        return properties;
    }
    private AccountUserDetails details(int id, long version, String role) {
        var user = new User(id, "alice", "hash", "alice@example.test", "A", "B", "123", role, 0, 0, null);
        user.setCredentialVersion(version);
        return new AccountUserDetails(user, List.of());
    }
    @Test void anotherInstanceRejectsChangedVersionsRolesAndRecreatedAccounts() {
        var issuer = new JwtUtil(properties());
        var verifier = new JwtUtil(properties());
        String token = issuer.generateToken(details(1, 0, "Client"));
        assertTrue(verifier.validateToken(token, details(1, 0, "Client")));
        assertFalse(verifier.validateToken(token, details(1, 1, "Client")));
        assertFalse(verifier.validateToken(token, details(2, 0, "Client")));
        assertFalse(verifier.validateToken(token, details(1, 0, "Owner")));
    }
    @Test void rejectsLegacyTokensEvenWithValidSignatureAndFutureExpiry() throws Exception {
        var key = Keys.hmacShaKeyFor(MessageDigest.getInstance("SHA-256")
                .digest(properties().getSecret().getBytes(StandardCharsets.UTF_8)));
        String token = Jwts.builder().subject("alice : Client")
                .expiration(new Date(System.currentTimeMillis() + 60000)).signWith(key).compact();
        assertFalse(new JwtUtil(properties()).validateToken(token, details(1, 0, "Client")));
    }
    @Test void rejectsExpiredTokens() {
        var properties = properties();
        properties.setExpirationMs(-1000);
        var jwt = new JwtUtil(properties);
        String token = jwt.generateToken(details(1, 0, "Client"));
        assertThrows(JwtException.class, () -> jwt.validateToken(token, details(1, 0, "Client")));
    }
    @Test void cannotIssueWithoutCredentialState() {
        assertThrows(IllegalArgumentException.class, () -> new JwtUtil(properties())
                .generateToken(new org.springframework.security.core.userdetails.User("alice", "hash", List.of())));
    }
}
