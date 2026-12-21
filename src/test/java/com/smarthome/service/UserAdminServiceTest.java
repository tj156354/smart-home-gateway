package com.smarthome.service;

import com.smarthome.model.User;
import com.smarthome.model.UserRole;
import com.smarthome.repository.PermissionGrantRepository;
import com.smarthome.repository.RefreshTokenRepository;
import com.smarthome.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class UserAdminServiceTest {

    @TempDir
    Path temp;
    private final UserRepository users = mock(UserRepository.class);
    private final PermissionGrantRepository grants = mock(PermissionGrantRepository.class);
    private final RefreshTokenRepository tokens = mock(RefreshTokenRepository.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private FileBrowserService files;
    private UserAdminService service;

    @BeforeEach
    void setUp() {
        files = new FileBrowserService(temp.toString(), false);
        service = new UserAdminService(users, grants, tokens, encoder, files);
    }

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

    @Test
    void createMakesPrivateFolderAndKeepsItPrivateAfterDelete() throws Exception {
        Files.createDirectories(temp.resolve("影音文件"));
        when(users.existsByUsernameIgnoreCase("alice")).thenReturn(false);
        when(encoder.encode(any())).thenReturn("hash");
        when(users.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        service.create("alice", "password123", "爱丽丝", UserRole.MEMBER);
        assertThat(Files.isDirectory(temp.resolve("影音文件/alice"))).isTrue();
        // 账号删除后文件夹仍在，且仍按私有对待（不会因用户名消失而变公开）
        assertThat(files.isPrivateRel("影音文件/alice/照片/a.jpg")).isTrue();
        assertThat(Files.isRegularFile(temp.resolve(".private-folders.json"))).isTrue();
        FileBrowserService reopened = new FileBrowserService(temp.toString(), false);
        reopened.prepareDirectories(); // 模拟重启：从登记文件恢复私有名
        assertThat(reopened.isPrivateRel("影音文件/alice/照片/a.jpg")).isTrue();
        assertThat(files.isPrivateRel("影音文件/照片/a.jpg")).isFalse();
    }
}
