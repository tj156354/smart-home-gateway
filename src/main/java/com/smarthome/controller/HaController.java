package com.smarthome.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.smarthome.model.HaArea;
import com.smarthome.model.HaDevice;
import com.smarthome.model.HaEntity;
import com.smarthome.model.PermissionTarget;
import com.smarthome.repository.HaAreaRepository;
import com.smarthome.repository.HaDeviceRepository;
import com.smarthome.repository.HaEntityRepository;
import com.smarthome.service.HaApiClient;
import com.smarthome.service.HaSyncService;
import com.smarthome.service.HaWebSocketService;
import com.smarthome.service.AuditService;
import com.smarthome.service.PermissionService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/ha")
public class HaController {
    private final HaEntityRepository entities;
    private final HaDeviceRepository devices;
    private final HaAreaRepository areas;
    private final HaApiClient api;
    private final HaSyncService sync;
    private final HaWebSocketService webSocket;
    private final PermissionService permissions;
    private final AuditService audit;

    public HaController(HaEntityRepository entities, HaDeviceRepository devices, HaAreaRepository areas,
                        HaApiClient api, HaSyncService sync, HaWebSocketService webSocket,
                        PermissionService permissions, AuditService audit) {
        this.entities = entities;
        this.devices = devices;
        this.areas = areas;
        this.api = api;
        this.sync = sync;
        this.webSocket = webSocket;
        this.permissions = permissions;
        this.audit = audit;
    }

    @GetMapping("/entities")
    public List<HaEntity> entities(@RequestParam(required = false) String domain,
                                   @RequestParam(defaultValue = "false") boolean includeHidden,
                                   Authentication authentication) {
        List<HaEntity> result = domain != null && !domain.isBlank()
                ? entities.findByDomainAndVisibleTrueOrderByNameAsc(domain)
                : includeHidden && permissions.isElevated(authentication.getName())
                    ? entities.findAll() : entities.findByVisibleTrueOrderBySortOrderAscNameAsc();
        if (permissions.isElevated(authentication.getName())) return result;
        return result.stream().filter(entity -> permissions.canView(authentication.getName(),
                PermissionTarget.ENTITY, entity.getEntityId())).toList();
    }

    @GetMapping("/entities/recent")
    public List<HaEntity> recentEntities(@RequestParam(defaultValue = "6") int limit,
                                         Authentication authentication) {
        return audit.recentEntityIds(authentication.getName(), limit).stream()
                .map(entities::findById)
                .flatMap(java.util.Optional::stream)
                .filter(HaEntity::isVisible)
                .filter(entity -> permissions.canView(authentication.getName(),
                        PermissionTarget.ENTITY, entity.getEntityId()))
                .toList();
    }

    @GetMapping("/entities/{entityId}")
    public HaEntity entity(@PathVariable String entityId, Authentication authentication) {
        if (!permissions.canView(authentication.getName(), PermissionTarget.ENTITY, entityId)) {
            throw new AccessDeniedException("无权查看该功能");
        }
        return entities.findById(entityId).orElseThrow();
    }

    @GetMapping("/cameras/{entityId}/image")
    public ResponseEntity<byte[]> cameraImage(@PathVariable String entityId, Authentication authentication) {
        permissions.requireView(authentication.getName(), PermissionTarget.ENTITY, entityId);
        HaEntity entity = entities.findById(entityId).orElseThrow();
        if (!"camera".equals(entity.getDomain())) throw new IllegalArgumentException("该实体不是摄像头");
        HaApiClient.BinaryResponse image = api.getCameraImage(entityId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store, private")
                .contentType(MediaType.parseMediaType(image.contentType()))
                .body(image.body());
    }

    @GetMapping("/devices")
    public List<HaDevice> devices(@RequestParam(defaultValue = "false") boolean pendingOnly,
                                  Authentication authentication) {
        List<HaDevice> result = pendingOnly ? devices.findByPendingTrueOrderByNameAsc() : devices.findAll();
        if (permissions.isElevated(authentication.getName())) return result;
        return result.stream().filter(device -> entities.findByDeviceIdOrderBySortOrderAscNameAsc(device.getDeviceId())
                .stream().anyMatch(entity -> permissions.canView(authentication.getName(),
                        PermissionTarget.ENTITY, entity.getEntityId()))).toList();
    }

    @GetMapping("/areas")
    public List<HaArea> areas() {
        return areas.findAll();
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return Map.of(
                "configured", sync.isConfigured(),
                "connected", webSocket.isConnected(),
                "lastSync", sync.getLastSync() == null ? "" : sync.getLastSync().toString(),
                "lastError", sync.getLastError() == null ? "" : sync.getLastError(),
                "entityCount", entities.count(),
                "visibleCount", entities.countByVisibleTrue(),
                "deviceCount", devices.count(),
                "offlineCount", entities.countByAvailableFalse(),
                "serverTime", Instant.now().toString());
    }

    @PostMapping("/sync")
    @PreAuthorize("hasAnyRole('MASTER','ADMIN')")
    public Map<String, String> sync() {
        sync.fullSync();
        return Map.of("status", "ok");
    }

    @PostMapping("/services/{domain}/{service}")
    public JsonNode callService(@PathVariable String domain, @PathVariable String service,
                                @RequestBody Map<String, Object> data, Authentication authentication) {
        String username = authentication.getName();
        Object target = data.get("entity_id");
        List<String> targetIds = target instanceof Collection<?> collection
                ? collection.stream().map(String::valueOf).toList()
                : target == null ? List.of() : List.of(String.valueOf(target));
        if (targetIds.isEmpty()) {
            permissions.requireControl(username, PermissionTarget.ACTION, domain + "." + service);
        } else {
            targetIds.forEach(id -> permissions.requireControl(username, PermissionTarget.ENTITY, id));
        }
        boolean highRisk = "lock".equals(domain) || "alarm_control_panel".equals(domain)
                || targetIds.stream().map(entities::findById).flatMap(java.util.Optional::stream)
                .anyMatch(HaEntity::isConfirmationRequired);
        if (highRisk && !Boolean.TRUE.equals(data.get("_confirmed"))) {
            throw new IllegalArgumentException("高风险操作需要二次确认");
        }
        Map<String, Object> command = new LinkedHashMap<>(data);
        command.remove("_confirmed");
        try {
            JsonNode result = api.callService(domain, service, command);
            if (targetIds.isEmpty()) {
                audit.record(username, "HA_SERVICE", domain + "." + service, null, true);
            } else {
                targetIds.forEach(id -> audit.record(username, "HA_ENTITY_CONTROL", id,
                        domain + "." + service, true));
            }
            return result;
        } catch (RuntimeException ex) {
            if (targetIds.isEmpty()) {
                audit.record(username, "HA_SERVICE", domain + "." + service, ex.getMessage(), false);
            } else {
                targetIds.forEach(id -> audit.record(username, "HA_ENTITY_CONTROL", id,
                        domain + "." + service + ": " + ex.getMessage(), false));
            }
            throw ex;
        }
    }
}
