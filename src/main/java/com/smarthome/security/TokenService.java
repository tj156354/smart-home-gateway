package com.smarthome.security;

import com.smarthome.model.User;
import com.smarthome.repository.UserRepository;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Base64;
import java.util.Date;

@Service
public class TokenService {
    private final SecretKey key;
    private final long accessExpirationSeconds;
    private final UserRepository users;
    private final SecureRandom random = new SecureRandom();

    public TokenService(@Value("${security.jwt.secret}") String secret,
                        @Value("${security.jwt.access-expiration-seconds:900}") long accessExpirationSeconds,
                        UserRepository users) {
        if (secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("JWT_SECRET 必须至少 32 字节");
        }
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.accessExpirationSeconds = accessExpirationSeconds;
        this.users = users;
    }

    public String createAccessToken(User user) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(user.getUsername())
                .claim("uid", String.valueOf(user.getId()))
                .claim("role", user.getRole().name())
                .claim("pwd", user.getPasswordChangedAt().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(accessExpirationSeconds)))
                .signWith(key)
                .compact();
    }

    public Claims parse(String token) {
        return Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
    }

    public boolean isValid(String token) {
        try {
            Claims claims = parse(token);
            String userId = claims.get("uid", String.class);
            Number passwordVersion = claims.get("pwd", Number.class);
            if (userId == null || passwordVersion == null) return false;
            return users.findById(Long.parseLong(userId)).filter(User::isEnabled)
                    .map(user -> user.getPasswordChangedAt().atZone(ZoneId.systemDefault())
                            .toInstant().toEpochMilli() == passwordVersion.longValue())
                    .orElse(false);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    public String createRefreshToken() {
        byte[] bytes = new byte[48];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public String hashRefreshToken(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            throw new IllegalStateException("无法计算令牌摘要", ex);
        }
    }

    public long getAccessExpirationSeconds() {
        return accessExpirationSeconds;
    }
}
