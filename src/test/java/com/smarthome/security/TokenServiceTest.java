package com.smarthome.security;

import com.smarthome.model.User;
import com.smarthome.model.UserRole;
import com.smarthome.repository.UserRepository;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TokenServiceTest {
    @Test
    void passwordChangeInvalidatesExistingAccessToken() {
        UserRepository users = mock(UserRepository.class);
        User user = new User();
        user.setId(7L);
        user.setUsername("owner");
        user.setRole(UserRole.MASTER);
        user.setEnabled(true);
        user.setPasswordChangedAt(LocalDateTime.now().minusMinutes(1));
        when(users.findById(7L)).thenReturn(Optional.of(user));
        TokenService service = new TokenService("test-secret-that-is-at-least-32-bytes-long", 900, users);

        String token = service.createAccessToken(user);
        assertThat(service.isValid(token)).isTrue();

        user.setPasswordChangedAt(LocalDateTime.now());
        assertThat(service.isValid(token)).isFalse();
    }

    @Test
    void disabledAccountInvalidatesAccessToken() {
        UserRepository users = mock(UserRepository.class);
        User user = new User();
        user.setId(8L);
        user.setUsername("member");
        user.setRole(UserRole.MEMBER);
        user.setEnabled(true);
        user.setPasswordChangedAt(LocalDateTime.now());
        when(users.findById(8L)).thenReturn(Optional.of(user));
        TokenService service = new TokenService("test-secret-that-is-at-least-32-bytes-long", 900, users);
        String token = service.createAccessToken(user);

        user.setEnabled(false);
        assertThat(service.isValid(token)).isFalse();
    }
}
