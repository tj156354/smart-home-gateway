package com.smarthome.service;

import com.smarthome.model.AuditLog;
import com.smarthome.repository.AuditLogRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuditServiceTest {
    @Test
    void recentEntityIdsKeepsOrderRemovesDuplicatesAndHonorsLimit() {
        AuditLogRepository logs = mock(AuditLogRepository.class);
        when(logs.findByUsernameAndActionAndSuccessTrueOrderByCreatedAtDesc(
                any(), any(), any(Pageable.class)))
                .thenReturn(List.of(
                        log("light.hall"),
                        log("light.hall"),
                        log(""),
                        log("camera.front"),
                        log("switch.kitchen")));
        AuditService service = new AuditService(logs);

        assertThat(service.recentEntityIds("member", 2))
                .containsExactly("light.hall", "camera.front");

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(logs).findByUsernameAndActionAndSuccessTrueOrderByCreatedAtDesc(
                org.mockito.ArgumentMatchers.eq("member"),
                org.mockito.ArgumentMatchers.eq("HA_ENTITY_CONTROL"), pageable.capture());
        assertThat(pageable.getValue().getPageSize()).isEqualTo(10);
    }

    @Test
    void recordUsesSystemActorAndTruncatesOversizedDetail() {
        AuditLogRepository logs = mock(AuditLogRepository.class);
        AuditService service = new AuditService(logs);

        service.record(null, "BACKUP", "config", "x".repeat(4100), true);

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(logs).save(captor.capture());
        AuditLog saved = captor.getValue();
        assertThat(saved.getUsername()).isEqualTo("system");
        assertThat(saved.getAction()).isEqualTo("BACKUP");
        assertThat(saved.getDetail()).hasSize(4000);
        assertThat(saved.isSuccess()).isTrue();
    }

    private AuditLog log(String target) {
        AuditLog log = new AuditLog();
        log.setTarget(target);
        return log;
    }
}
