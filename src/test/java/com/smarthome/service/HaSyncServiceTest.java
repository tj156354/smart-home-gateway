package com.smarthome.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarthome.model.HaEntity;
import com.smarthome.repository.HaAreaRepository;
import com.smarthome.repository.HaDeviceRepository;
import com.smarthome.repository.HaEntityRepository;
import com.smarthome.websocket.DeviceStateHandler;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class HaSyncServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final HaEntityRepository entities = mock(HaEntityRepository.class);
    private final DeviceStateHandler broadcaster = mock(DeviceStateHandler.class);
    private final AutomationEngine automations = mock(AutomationEngine.class);

    private HaSyncService service() {
        when(entities.save(any(HaEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        return new HaSyncService(mock(HaApiClient.class), entities, mock(HaDeviceRepository.class),
                mock(HaAreaRepository.class), mapper, broadcaster, automations);
    }

    private HaEntity existing(String state, Instant lastUpdated) {
        HaEntity e = new HaEntity();
        e.setEntityId("light.hall");
        e.setState(state);
        e.setLastUpdated(lastUpdated);
        return e;
    }

    @Test
    void staleFullSyncSnapshotDoesNotOverwriteNewerRealtimeState() throws Exception {
        Instant newer = Instant.parse("2026-12-09T14:00:00Z");
        HaEntity stored = existing("off", newer);
        when(entities.findById("light.hall")).thenReturn(Optional.of(stored));
        String stale = "{\"entity_id\":\"light.hall\",\"state\":\"on\","
                + "\"last_updated\":\"2026-12-09T13:55:00.000000+00:00\",\"attributes\":{}}";

        HaEntity result = service().updateState(mapper.readTree(stale), true);

        assertThat(result.getState()).isEqualTo("off");
        assertThat(result.getLastUpdated()).isEqualTo(newer);
        verify(entities, never()).save(any());
        verifyNoInteractions(broadcaster, automations);
    }

    @Test
    void newerStateAppliesAndKeepsHaTimestamp() throws Exception {
        Instant older = Instant.parse("2026-12-09T13:00:00Z");
        HaEntity stored = existing("off", older);
        when(entities.findById("light.hall")).thenReturn(Optional.of(stored));
        String fresh = "{\"entity_id\":\"light.hall\",\"state\":\"on\","
                + "\"last_updated\":\"2026-12-09T14:00:00.123456+00:00\","
                + "\"attributes\":{\"friendly_name\":\"玄关灯\"}}";

        HaEntity result = service().updateState(mapper.readTree(fresh), true);

        assertThat(result.getState()).isEqualTo("on");
        assertThat(result.getLastUpdated()).isEqualTo(Instant.parse("2026-12-09T14:00:00.123456Z"));
        verify(broadcaster).broadcast(eq("ha_state"), any(HaEntity.class));
        verify(automations).onHaState(eq("light.hall"), eq("off"), eq("on"), any());
    }

    @Test
    void missingLastUpdatedFallsBackToNowAndStillApplies() throws Exception {
        HaEntity stored = existing("off", Instant.parse("2026-12-09T13:00:00Z"));
        when(entities.findById("light.hall")).thenReturn(Optional.of(stored));
        String noTime = "{\"entity_id\":\"light.hall\",\"state\":\"on\",\"attributes\":{}}";

        Instant before = Instant.now();
        HaEntity result = service().updateState(mapper.readTree(noTime), false);

        assertThat(result.getState()).isEqualTo("on");
        assertThat(result.getLastUpdated()).isAfterOrEqualTo(before);
    }

    @Test
    void newEntityIsCreatedEvenWithOldTimestamp() throws Exception {
        when(entities.findById("light.new")).thenReturn(Optional.empty());
        String state = "{\"entity_id\":\"light.new\",\"state\":\"on\","
                + "\"last_updated\":\"2020-01-01T00:00:00+00:00\",\"attributes\":{}}";

        HaEntity result = service().updateState(mapper.readTree(state), false);

        assertThat(result.getEntityId()).isEqualTo("light.new");
        assertThat(result.getState()).isEqualTo("on");
        verify(entities).save(any(HaEntity.class));
    }
}