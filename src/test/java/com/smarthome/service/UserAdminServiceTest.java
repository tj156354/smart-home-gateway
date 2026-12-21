package com.smarthome.service;

import com.smarthome.model.User;
import com.smarthome.model.UserRole;
import com.smarthome.repository.PermissionGrantRepository;
import com.smarthome.repository.RefreshTokenRepository;
import com.smarthome.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class UserAdminServiceTest {

    private final UserRepository users = mock(UserRepository.class);
    private final PermissionGrantRepository grants = mock(PermissionGrantRepository.class);
    private final RefreshTokenRepository tokens = mock(RefreshTokenRepository.class);
    private final UserAdminService service = new UserAdminService(users, grants, tokens, mock(PasswordEncoder.class));

    private User user(long id, UserRole role) {
        User user = new User();
        user.setId(id);
        user.setUsername(role == UserRole.MASTER ? "tj" : "member");
        user.setRole(role);
        when(users.findById(id)).thenReturn(Optional.of(user));
        return user;
    }

    @Test
    void deleteClearsTokensAndGrantsThenUser() {
        User member = user(2L, UserRole.MEMBER);
        service.delete(2L);
        verify(tokens).deleteByUser(member);
        verify(grants).deleteByUser(member);
        verify(users).delete(member);
    }

    @Test
    void masterCannotBeDeleted() {
        User master = user(1L, UserRole.MASTER);
        assertThatThrownBy(() -> service.delete(1L)).isInstanceOf(IllegalArgumentException.class);
        verify(users, never()).delete(master);
        verify(tokens, never()).deleteByUser(master);
    }

    @Test
    void resetPasswordStillValidatesLength() {
        user(2L, UserRole.MEMBER);
        assertThatThrownBy(() -> service.resetPassword(2L, "short"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
