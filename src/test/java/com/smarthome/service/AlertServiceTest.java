package com.smarthome.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarthome.model.AutomationExecution;
import com.smarthome.model.HaEntity;
import com.smarthome.model.PermissionTarget;
import com.smarthome.repository.AutomationExecutionRepository;
import com.smarthome.repository.HaEntityRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AlertServiceTest {
    @Test
    void reportsVisibleOfflineAndLowBatteryEntities() {
        HaEntityRepository entities = mock(HaEntityRepository.class);
        AutomationExecutionRepository executions = mock(AutomationExecutionRepository.class);
        HaSyncService sync = mock(HaSyncService.class);
        HaWebSocketService webSocket = mock(HaWebSocketService.class);
        PermissionService permissions = mock(PermissionService.class);
        HaEntity battery = entity("sensor.button_battery", "按钮电池", "15", true,
                "{\"device_class\":\"battery\"}");
        HaEntity offline = entity("light.hall", "玄关灯", "unavailable", false, "{}");
        when(entities.findAll()).thenReturn(List.of(battery, offline));
        when(permissions.canView(eq("owner"), any(PermissionTarget.class), anyString())).thenReturn(true);
        when(executions.findByStatusAndStartedAtAfterOrderByStartedAtDesc(
                eq("FAILED"), any(Instant.class), any(Pageable.class))).thenReturn(List.of());

        AlertService service = new AlertService(entities, executions, sync, webSocket,
                permissions, new ObjectMapper(), spaceAvailable(), 20);

        assertThat(service.active("owner")).extracting(AlertService.AlertView::type)
                .containsExactlyInAnyOrder("LOW_BATTERY", "DEVICE_OFFLINE");
    }

    @Test
    void reportsRecentAutomationFailure() {
        HaEntityRepository entities = mock(HaEntityRepository.class);
        AutomationExecutionRepository executions = mock(AutomationExecutionRepository.class);
        PermissionService permissions = mock(PermissionService.class);
        AutomationExecution failure = new AutomationExecution();
        failure.setId(7L);
        failure.setRuleId(2L);
        failure.setRuleName("回家模式");
        failure.setStatus("FAILED");
        failure.setDetail("HA 请求失败");
        when(entities.findAll()).thenReturn(List.of());
        when(permissions.canView("owner", PermissionTarget.PAGE, "automation")).thenReturn(true);
        when(executions.findByStatusAndStartedAtAfterOrderByStartedAtDesc(
                eq("FAILED"), any(Instant.class), any(Pageable.class))).thenReturn(List.of(failure));

        AlertService service = new AlertService(entities, executions, mock(HaSyncService.class),
                mock(HaWebSocketService.class), permissions, new ObjectMapper(), spaceAvailable(), 20);

        assertThat(service.active("owner")).singleElement().satisfies(alert -> {
            assertThat(alert.type()).isEqualTo("AUTOMATION_FAILED");
            assertThat(alert.message()).contains("HA 请求失败");
        });
    }

    @Test
    void reportsFamilySpaceOffline() {
        HaEntityRepository entities = mock(HaEntityRepository.class);
        AutomationExecutionRepository executions = mock(AutomationExecutionRepository.class);
        PermissionService permissions = mock(PermissionService.class);
        FamilySpaceService familySpace = mock(FamilySpaceService.class);
        when(entities.findAll()).thenReturn(List.of());
        when(executions.findByStatusAndStartedAtAfterOrderByStartedAtDesc(
                eq("FAILED"), any(Instant.class), any(Pageable.class))).thenReturn(List.of());
        when(familySpace.status()).thenReturn(new FamilySpaceService.StatusView(
                false, "/mnt/family", 0, 0, "外接硬盘未连接"));

        AlertService service = new AlertService(entities, executions, mock(HaSyncService.class),
                mock(HaWebSocketService.class), permissions, new ObjectMapper(), familySpace, 20);

        assertThat(service.active("owner")).singleElement().satisfies(alert -> {
            assertThat(alert.type()).isEqualTo("FAMILY_SPACE_OFFLINE");
            assertThat(alert.message()).contains("外接硬盘未连接");
        });
    }

    private FamilySpaceService spaceAvailable() {
        FamilySpaceService familySpace = mock(FamilySpaceService.class);
        when(familySpace.status()).thenReturn(new FamilySpaceService.StatusView(
                true, "/mnt/family", 1000, 500, ""));
        return familySpace;
    }

    private HaEntity entity(String id, String name, String state, boolean available, String attributes) {
        HaEntity entity = new HaEntity();
        entity.setEntityId(id);
        entity.setDomain(id.substring(0, id.indexOf('.')));
        entity.setName(name);
        entity.setState(state);
        entity.setAvailable(available);
        entity.setVisible(true);
        entity.setAttributesJson(attributes);
        entity.setLastUpdated(Instant.now());
        return entity;
    }
}
