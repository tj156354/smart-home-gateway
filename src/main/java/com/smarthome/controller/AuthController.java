package com.smarthome.controller;

import com.smarthome.dto.AuthResponse;
import com.smarthome.dto.UserView;
import com.smarthome.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService auth;

    public AuthController(AuthService auth) {
        this.auth = auth;
    }

    @GetMapping("/status")
    public Map<String, Boolean> status() {
        return Map.of("requiresSetup", auth.requiresSetup());
    }

    @PostMapping("/setup")
    public ResponseEntity<?> setup(@Valid @RequestBody SetupRequest request) {
        try {
            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(auth.setup(request.username(), request.password(), request.displayName()));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return ResponseEntity.badRequest().body(Map.of("message", ex.getMessage()));
        }
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@Valid @RequestBody LoginRequest request, HttpServletRequest servletRequest) {
        String ip = servletRequest.getRemoteAddr();
        try {
            return ResponseEntity.ok(auth.login(request.username(), request.password(),
                    request.username().toLowerCase() + "|" + ip));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("message", ex.getMessage()));
        }
    }

    @PostMapping("/refresh")
    public ResponseEntity<?> refresh(@Valid @RequestBody RefreshRequest request) {
        try {
            return ResponseEntity.ok(auth.refresh(request.refreshToken()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("message", ex.getMessage()));
        }
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@RequestBody(required = false) RefreshRequest request) {
        auth.logout(request == null ? null : request.refreshToken());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    public UserView me(Authentication authentication) {
        return auth.currentUser(authentication.getName());
    }

    public record SetupRequest(@NotBlank @Size(min = 3, max = 32) String username,
                               @NotBlank @Size(min = 8, max = 72) String password,
                               @Size(max = 64) String displayName) {}

    public record LoginRequest(@NotBlank String username, @NotBlank String password) {}
    public record RefreshRequest(@NotBlank String refreshToken) {}
}
