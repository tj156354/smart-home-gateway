package com.smarthome.security;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class LoginAttemptService {
    private static final int MAX_FAILURES = 5;
    private static final long LOCK_SECONDS = 600;
    private final ConcurrentHashMap<String, Attempt> attempts = new ConcurrentHashMap<>();

    public boolean isBlocked(String key) {
        Attempt attempt = attempts.get(key);
        if (attempt == null) return false;
        if (attempt.lockedUntil != null && attempt.lockedUntil.isAfter(Instant.now())) return true;
        if (attempt.lockedUntil != null) attempts.remove(key);
        return false;
    }

    public void failed(String key) {
        attempts.compute(key, (ignored, old) -> {
            int failures = old == null ? 1 : old.failures + 1;
            Instant lockedUntil = failures >= MAX_FAILURES ? Instant.now().plusSeconds(LOCK_SECONDS) : null;
            return new Attempt(failures, lockedUntil);
        });
    }

    public void succeeded(String key) {
        attempts.remove(key);
    }

    private record Attempt(int failures, Instant lockedUntil) {}
}
