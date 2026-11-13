package com.smarthome.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarthome.model.PermissionGrant;
import com.smarthome.model.PermissionTarget;
import com.smarthome.model.User;
import com.smarthome.model.UserRole;
import com.smarthome.repository.*;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ConfigBackupServiceTest {
    @Test
    void exportedConfigurationNeverContainsCredentials() throws Exception {
        HaEntityRepository entities = mock(HaEntityRepository.class);
        TreeNodeRepository nodes = mock(TreeNodeRepository.class);
        AutomationRuleRepository rules = mock(AutomationRuleRepository.class);
        PermissionGrantRepository grants = mock(PermissionGrantRepository.class);
        UserRepository users = mock(UserRepository.class);
        User member = new User();
        member.setUsername("member");
        member.setDisplayName("成员");
        member.setRole(UserRole.MEMBER);
        member.setPasswordHash("bcrypt-secret-value");
        PermissionGrant grant = new PermissionGrant();
        grant.setUser(member);
        grant.setTargetType(PermissionTarget.ENTITY);
        grant.setTargetId("light.hall");
        grant.setCanView(true);
        when(entities.findAll()).thenReturn(List.of());
        when(nodes.findAllByOrderByParentIdAscSortOrderAscNameAsc()).thenReturn(List.of());
        when(rules.findAllByOrderByNameAsc()).thenReturn(List.of());
        when(users.findAll()).thenReturn(List.of(member));
        when(grants.findAll()).thenReturn(List.of(grant));
        ConfigBackupService service = new ConfigBackupService(entities, nodes, rules, grants, users,
                mock(AutomationService.class), mock(DataSource.class), "./target/test-backups", false, 2);

        String json = new ObjectMapper().findAndRegisterModules().writeValueAsString(service.exportConfig());

        assertThat(json).contains("light.hall", "member");
        assertThat(json).doesNotContain("password", "bcrypt-secret-value", "jwt", "refreshToken", "haToken");
    }
}
