package com.smarthome.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarthome.model.HaEntity;
import com.smarthome.model.PermissionTarget;
import com.smarthome.repository.HaAreaRepository;
import com.smarthome.repository.HaDeviceRepository;
import com.smarthome.repository.HaEntityRepository;
import com.smarthome.service.AuditService;
import com.smarthome.service.HaApiClient;
import com.smarthome.service.HaSyncService;
import com.smarthome.service.HaWebSocketService;
import com.smarthome.service.PermissionService;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HaControllerTest {
    private final HaEntityRepository entities = mock(HaEntityRepository.class);
    private final HaApiClient api = mock(HaApiClient.class);
    private final PermissionService permissions = mock(PermissionService.class);
    private final AuditService audit = mock(AuditService.class);
    private final Authentication authentication = mock(Authentication.class);
    private final HaController controller = new HaController(
            entities,
            mock(HaDeviceRepository.class),
            mock(HaAreaRepository.class),
            api,
            mock(HaSyncService.class),
            mock(HaWebSocketService.class),
            permissions,
            audit);

    @Test
    void rejectsHighRiskEntityWithoutConfirmation() {
        HaEntity entity = entity("switch.main_power", "switch", true, true);
        when(authentication.getName()).thenReturn("owner");
        when(entities.findById(entity.getEntityId())).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> controller.callService("switch", "turn_off",
                Map.of("entity_id", entity.getEntityId()), authentication))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("二次确认");

        verify(permissions).requireControl("owner", PermissionTarget.ENTITY, entity.getEntityId());
        verify(api, never()).callService(any(), any(), any());
    }

    @Test
    void confirmedHighRiskCallDoesNotForwardConfirmationFlag() {
        HaEntity entity = entity("lock.front_door", "lock", true, false);
        JsonNode response = new ObjectMapper().createArrayNode();
        when(authentication.getName()).thenReturn("owner");
        when(entities.findById(entity.getEntityId())).thenReturn(Optional.of(entity));
        when(api.callService(eq("lock"), eq("unlock"), any())).thenReturn(response);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("entity_id", entity.getEntityId());
        request.put("_confirmed", true);

        assertThat(controller.callService("lock", "unlock", request, authentication)).isSameAs(response);

        verify(api).callService("lock", "unlock", Map.of("entity_id", entity.getEntityId()));
        verify(audit).record("owner", "HA_ENTITY_CONTROL", entity.getEntityId(), "lock.unlock", true);
    }

    @Test
    void cameraImageUsesAuthenticatedProxyAndDisablesCaching() {
        HaEntity camera = entity("camera.front", "camera", true, false);
        byte[] body = {1, 2, 3};
        when(authentication.getName()).thenReturn("member");
        when(entities.findById(camera.getEntityId())).thenReturn(Optional.of(camera));
        when(api.getCameraImage(camera.getEntityId()))
                .thenReturn(new HaApiClient.BinaryResponse("image/png", body));

        ResponseEntity<byte[]> response = controller.cameraImage(camera.getEntityId(), authentication);

        verify(permissions).requireView("member", PermissionTarget.ENTITY, camera.getEntityId());
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store, private");
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("image/png");
        assertThat(response.getBody()).containsExactly(body);
    }

    @Test
    void recentEntitiesFiltersHiddenAndUnauthorizedEntries() {
        HaEntity visible = entity("light.hall", "light", true, false);
        HaEntity hidden = entity("switch.hidden", "switch", false, false);
        HaEntity denied = entity("camera.private", "camera", true, false);
        when(authentication.getName()).thenReturn("member");
        when(audit.recentEntityIds("member", 6))
                .thenReturn(List.of(visible.getEntityId(), hidden.getEntityId(), denied.getEntityId()));
        when(entities.findById(visible.getEntityId())).thenReturn(Optional.of(visible));
        when(entities.findById(hidden.getEntityId())).thenReturn(Optional.of(hidden));
        when(entities.findById(denied.getEntityId())).thenReturn(Optional.of(denied));
        when(permissions.canView("member", PermissionTarget.ENTITY, visible.getEntityId())).thenReturn(true);
        when(permissions.canView("member", PermissionTarget.ENTITY, denied.getEntityId())).thenReturn(false);

        assertThat(controller.recentEntities(6, authentication))
                .extracting(HaEntity::getEntityId)
                .containsExactly(visible.getEntityId());
    }

    private HaEntity entity(String id, String domain, boolean visible, boolean confirmationRequired) {
        HaEntity entity = new HaEntity();
        entity.setEntityId(id);
        entity.setDomain(domain);
        entity.setName(id);
        entity.setVisible(visible);
        entity.setConfirmationRequired(confirmationRequired);
        return entity;
    }
}
