package com.smarthome.service;

import com.smarthome.model.*;
import com.smarthome.repository.PermissionGrantRepository;
import com.smarthome.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PermissionServiceTest {
    @Test
    void memberNeedsExplicitControlGrant() {
        UserRepository users = mock(UserRepository.class);
        PermissionGrantRepository grants = mock(PermissionGrantRepository.class);
        User member = new User();
        member.setUsername("member");
        member.setRole(UserRole.MEMBER);
        member.setEnabled(true);
        when(users.findByUsernameIgnoreCase("member")).thenReturn(Optional.of(member));
        when(grants.findByUserAndTargetTypeAndTargetId(member, PermissionTarget.ENTITY, "light.living"))
                .thenReturn(Optional.empty());
        PermissionService service = new PermissionService(users, grants);

        assertThat(service.canView("member", PermissionTarget.ENTITY, "light.living")).isFalse();
        assertThatThrownBy(() -> service.requireControl("member", PermissionTarget.ENTITY, "light.living"))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void masterAlwaysHasAccess() {
        UserRepository users = mock(UserRepository.class);
        PermissionGrantRepository grants = mock(PermissionGrantRepository.class);
        User master = new User();
        master.setUsername("owner");
        master.setRole(UserRole.MASTER);
        master.setEnabled(true);
        when(users.findByUsernameIgnoreCase("owner")).thenReturn(Optional.of(master));
        PermissionService service = new PermissionService(users, grants);

        assertThat(service.canView("owner", PermissionTarget.ENTITY, "camera.front")).isTrue();
        assertThat(service.canControl("owner", PermissionTarget.ENTITY, "lock.front")).isTrue();
    }
}
