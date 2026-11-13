package com.smarthome.service;

import com.smarthome.dto.AuthResponse;
import com.smarthome.dto.UserView;
import com.smarthome.model.RefreshToken;
import com.smarthome.model.User;
import com.smarthome.model.UserRole;
import com.smarthome.repository.RefreshTokenRepository;
import com.smarthome.repository.UserRepository;
import com.smarthome.security.LoginAttemptService;
import com.smarthome.security.TokenService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Service
public class AuthService {
    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordEncoder passwordEncoder;
    private final AuthenticationManager authenticationManager;
    private final TokenService tokens;
    private final LoginAttemptService loginAttempts;
    private final long refreshExpirationDays;

    public AuthService(UserRepository users, RefreshTokenRepository refreshTokens,
                       PasswordEncoder passwordEncoder, AuthenticationManager authenticationManager,
                       TokenService tokens, LoginAttemptService loginAttempts,
                       @Value("${security.jwt.refresh-expiration-days:30}") long refreshExpirationDays) {
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.passwordEncoder = passwordEncoder;
        this.authenticationManager = authenticationManager;
        this.tokens = tokens;
        this.loginAttempts = loginAttempts;
        this.refreshExpirationDays = refreshExpirationDays;
    }

    public boolean requiresSetup() {
        return !users.existsByRole(UserRole.MASTER);
    }

    @Transactional
    public synchronized AuthResponse setup(String username, String password, String displayName) {
        if (!requiresSetup()) throw new IllegalStateException("主账号已经初始化");
        validateCredentials(username, password);
        User user = new User();
        user.setUsername(username.trim());
        user.setDisplayName(displayName == null || displayName.isBlank() ? username.trim() : displayName.trim());
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setRole(UserRole.MASTER);
        user.setEnabled(true);
        users.save(user);
        return issue(user);
    }

    @Transactional
    public AuthResponse login(String username, String password, String clientKey) {
        if (loginAttempts.isBlocked(clientKey)) throw new IllegalStateException("登录失败次数过多，请十分钟后重试");
        try {
            authenticationManager.authenticate(new UsernamePasswordAuthenticationToken(username, password));
            loginAttempts.succeeded(clientKey);
        } catch (AuthenticationException ex) {
            loginAttempts.failed(clientKey);
            throw new IllegalArgumentException("用户名或密码错误");
        }
        User user = users.findByUsernameIgnoreCase(username).orElseThrow();
        return issue(user);
    }

    @Transactional
    public AuthResponse refresh(String rawToken) {
        String hash = tokens.hashRefreshToken(rawToken);
        RefreshToken saved = refreshTokens.findByTokenHash(hash)
                .orElseThrow(() -> new IllegalArgumentException("刷新令牌无效"));
        if (saved.isRevoked() || saved.getExpiresAt().isBefore(Instant.now()) || !saved.getUser().isEnabled()) {
            throw new IllegalArgumentException("刷新令牌已失效");
        }
        saved.setRevoked(true);
        refreshTokens.save(saved);
        return issue(saved.getUser());
    }

    @Transactional
    public void logout(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) return;
        refreshTokens.findByTokenHash(tokens.hashRefreshToken(rawToken)).ifPresent(token -> {
            token.setRevoked(true);
            refreshTokens.save(token);
        });
    }

    public UserView currentUser(String username) {
        return users.findByUsernameIgnoreCase(username).map(UserView::from)
                .orElseThrow(() -> new IllegalArgumentException("账号不存在"));
    }

    private AuthResponse issue(User user) {
        String rawRefresh = tokens.createRefreshToken();
        RefreshToken stored = new RefreshToken();
        stored.setUser(user);
        stored.setTokenHash(tokens.hashRefreshToken(rawRefresh));
        stored.setExpiresAt(Instant.now().plusSeconds(refreshExpirationDays * 86400));
        stored.setRevoked(false);
        refreshTokens.save(stored);
        return new AuthResponse(tokens.createAccessToken(user), rawRefresh,
                tokens.getAccessExpirationSeconds(), UserView.from(user));
    }

    private void validateCredentials(String username, String password) {
        if (username == null || !username.trim().matches("[A-Za-z0-9_\\-]{3,32}")) {
            throw new IllegalArgumentException("用户名需为 3-32 位字母、数字、下划线或短横线");
        }
        if (password == null || password.length() < 8 || password.length() > 72) {
            throw new IllegalArgumentException("密码长度需为 8-72 位");
        }
    }
}
