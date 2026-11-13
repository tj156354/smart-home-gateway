package com.smarthome.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarthome.model.AutomationExecution;
import com.smarthome.model.HaEntity;
import com.smarthome.model.PermissionTarget;
import com.smarthome.repository.AutomationExecutionRepository;
import com.smarthome.repository.HaEntityRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@Service
public class AlertService {
    private final HaEntityRepository entities;
    private final AutomationExecutionRepository executions;
    private final HaSyncService sync;
    private final HaWebSocketService webSocket;
    private final PermissionService permissions;
    private final ObjectMapper mapper;
    private final FamilySpaceService familySpace;
    private final double lowBatteryThreshold;

    public AlertService(HaEntityRepository entities, AutomationExecutionRepository executions,
                        HaSyncService sync, HaWebSocketService webSocket, PermissionService permissions,
                        ObjectMapper mapper, FamilySpaceService familySpace,
                        @Value("${alerts.low-battery-threshold:20}") double lowBatteryThreshold) {
        this.entities = entities;
        this.executions = executions;
        this.sync = sync;
        this.webSocket = webSocket;
        this.permissions = permissions;
        this.mapper = mapper;
        this.familySpace = familySpace;
        this.lowBatteryThreshold = lowBatteryThreshold;
    }

    public List<AlertView> active(String username) {
        List<AlertView> alerts = new ArrayList<>();
        if (sync.isConfigured() && !webSocket.isConnected()) {
            String detail = sync.getLastError();
            alerts.add(new AlertView("ha-connection", "HA_CONNECTION", "CRITICAL",
                    "Home Assistant 连接中断", detail == null || detail.isBlank()
                    ? "网关正在自动重连，请检查 HA 服务或网络。" : detail, null, Instant.now()));
        }

        for (HaEntity entity : entities.findAll()) {
            if (!entity.isVisible() || !permissions.canView(username, PermissionTarget.ENTITY, entity.getEntityId())) {
                continue;
            }
            String name = entity.getDisplayName() == null || entity.getDisplayName().isBlank()
                    ? entity.getName() : entity.getDisplayName();
            if (!entity.isAvailable()) {
                alerts.add(new AlertView("offline:" + entity.getEntityId(), "DEVICE_OFFLINE", "WARNING",
                        name + "离线", "请检查设备供电、网络或 HA 集成状态。", entity.getEntityId(),
                        entity.getLastUpdated()));
            }
            Double battery = batteryLevel(entity);
            if (battery != null && battery <= lowBatteryThreshold) {
                alerts.add(new AlertView("battery:" + entity.getEntityId(), "LOW_BATTERY", "WARNING",
                        name + "电量低", "当前电量 " + Math.round(battery) + "% ，请及时更换或充电。",
                        entity.getEntityId(), entity.getLastUpdated()));
            }
        }

        if (permissions.canView(username, PermissionTarget.PAGE, "automation")) {
            List<AutomationExecution> failures = executions.findByStatusAndStartedAtAfterOrderByStartedAtDesc(
                    "FAILED", Instant.now().minus(24, ChronoUnit.HOURS), PageRequest.of(0, 10));
            failures.forEach(item -> alerts.add(new AlertView("automation:" + item.getId(),
                    "AUTOMATION_FAILED", "ERROR", "自动化执行失败：" + item.getRuleName(),
                    item.getDetail(), null, item.getStartedAt())));
        }

        FamilySpaceService.StatusView spaceStatus = familySpace.status();
        if (!spaceStatus.available()) {
            alerts.add(new AlertView("family-space", "FAMILY_SPACE_OFFLINE", "WARNING",
                    "家庭空间不可用", spaceStatus.message(), null, Instant.now()));
        }

        return alerts.stream()
                .sorted(Comparator.comparing(AlertView::occurredAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(50)
                .toList();
    }

    private Double batteryLevel(HaEntity entity) {
        try {
            JsonNode attributes = mapper.readTree(entity.getAttributesJson() == null ? "{}" : entity.getAttributesJson());
            if (attributes.path("battery_level").isNumber()) return attributes.path("battery_level").asDouble();
            if ("battery".equals(attributes.path("device_class").asText())) {
                String value = entity.getState() == null ? "" : entity.getState().replace("%", "").trim();
                return value.isBlank() ? null : Double.valueOf(value);
            }
        } catch (Exception ignored) {
            // 非标准电池属性不应影响其他告警。
        }
        return null;
    }

    public record AlertView(String id, String type, String severity, String title,
                            String message, String entityId, Instant occurredAt) {}
}
