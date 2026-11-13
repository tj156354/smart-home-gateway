package com.smarthome.service;

import com.smarthome.model.AuditLog;
import com.smarthome.repository.AuditLogRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.List;

@Service
public class AuditService {
    private final AuditLogRepository logs;

    public AuditService(AuditLogRepository logs) {
        this.logs = logs;
    }

    public void record(String username, String action, String target, String detail, boolean success) {
        AuditLog log = new AuditLog();
        log.setUsername(username == null ? "system" : username);
        log.setAction(action);
        log.setTarget(target);
        log.setDetail(detail != null && detail.length() > 4000 ? detail.substring(0, 4000) : detail);
        log.setSuccess(success);
        logs.save(log);
    }

    public List<AuditLog> recent(int limit) {
        return logs.findAllByOrderByCreatedAtDesc(PageRequest.of(0, Math.max(1, Math.min(limit, 200))));
    }

    public List<String> recentEntityIds(String username, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 20));
        List<AuditLog> recent = logs.findByUsernameAndActionAndSuccessTrueOrderByCreatedAtDesc(
                username, "HA_ENTITY_CONTROL", PageRequest.of(0, safeLimit * 5));
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (AuditLog log : recent) {
            if (log.getTarget() != null && !log.getTarget().isBlank()) ids.add(log.getTarget());
            if (ids.size() >= safeLimit) break;
        }
        return List.copyOf(ids);
    }
}
