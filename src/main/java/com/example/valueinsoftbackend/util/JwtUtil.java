package com.example.valueinsoftbackend.util;

import com.example.valueinsoftbackend.Config.JwtProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

@Service
public class JwtUtil {

    private final JwtProperties jwtProperties;

    public JwtUtil(JwtProperties jwtProperties) {
        this.jwtProperties = jwtProperties;
    }

    private SecretKey getSigningKey() {
        try {
            // JJWT 0.12.5 requires >= 256-bit (32 byte) keys for HMAC-SHA.
            // We hash the secret to ensure it always meets this requirement regardless of the raw input length.
            byte[] rawSecret = jwtProperties.getSecret().getBytes(StandardCharsets.UTF_8);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashedSecret = digest.digest(rawSecret);
            return Keys.hmacShaKeyFor(hashedSecret);
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("Failed to initialize security digest for JWT", e);
        }
    }

    public String extractUsername(String token) {
        return extractClaim(token, Claims::getSubject);
    }

    public Date extractExpiration(String token) {
        return extractClaim(token, Claims::getExpiration);
    }

    public <T> T extractClaim(String token, Function<Claims, T> claimsResolver) {
        final Claims claims = extractAllClaims(token);
        return claimsResolver.apply(claims);
    }

    public Claims extractAllClaims(String token) {
        return Jwts.parser()
                .verifyWith(getSigningKey())
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    public String generateToken(UserDetails userDetails) {
        if (!(userDetails instanceof com.example.valueinsoftbackend.SecurityPack.AccountUserDetails account)) {
            throw new IllegalArgumentException("Account credential state is required");
        }
        Map<String, Object> claims = new HashMap<>();
        claims.put("credential_version", account.getCredentialVersion());
        claims.put("user_id", account.getUserId());
        return createToken(claims, userDetails.getUsername());
    }

    private String createToken(Map<String, Object> claims, String subject) {
        return Jwts.builder()
                .claims(claims)
                .subject(subject)
                .issuedAt(new Date(System.currentTimeMillis()))
                .expiration(new Date(System.currentTimeMillis() + jwtProperties.getExpirationMs()))
                .signWith(getSigningKey())
                .compact();
    }

    public Boolean validateToken(String token, UserDetails userDetails) {
        if (!(userDetails instanceof com.example.valueinsoftbackend.SecurityPack.AccountUserDetails account)) return false;
        Claims claims = extractAllClaims(token);
        Long version = claims.get("credential_version", Long.class);
        Integer userId = claims.get("user_id", Integer.class);
        return version != null && userId != null
                && version == account.getCredentialVersion() && userId == account.getUserId()
                && account.getUsername().equals(claims.getSubject())
                && claims.getExpiration() != null && claims.getExpiration().after(new Date());
    }
}
