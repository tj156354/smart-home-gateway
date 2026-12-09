package com.smarthome.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarthome.model.HaArea;
import com.smarthome.model.HaDevice;
import com.smarthome.model.HaEntity;
import com.smarthome.repository.HaAreaRepository;
import com.smarthome.repository.HaDeviceRepository;
import com.smarthome.repository.HaEntityRepository;
import com.smarthome.websocket.DeviceStateHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

@Service
public class HaSyncService {
    private static final Logger log = LoggerFactory.getLogger(HaSyncService.class);
    private final HaApiClient api;
    private final HaEntityRepository entities;
    private final HaDeviceRepository devices;
    private final HaAreaRepository areas;
    private final ObjectMapper mapper;
    private final DeviceStateHandler broadcaster;
    private final AutomationEngine automations;
    private volatile Instant lastSync;
    private volatile String lastError;

    public HaSyncService(HaApiClient api, HaEntityRepository entities, HaDeviceRepository devices,
                         HaAreaRepository areas, ObjectMapper mapper, DeviceStateHandler broadcaster,
                         AutomationEngine automations) {
        this.api = api;
        this.entities = entities;
        this.devices = devices;
        this.areas = areas;
        this.mapper = mapper;
        this.broadcaster = broadcaster;
        this.automations = automations;
    }

    @Scheduled(initialDelay = 8000, fixedDelayString = "${home-assistant.sync-interval-seconds:300}000")
    public void scheduledSync() {
        if (api.isConfigured()) fullSync();
    }

    @Transactional
    public synchronized void fullSync() {
        try {
            JsonNode states = api.getStates();
            Set<String> seen = new HashSet<>();
            for (JsonNode state : states) {
                String entityId = state.path("entity_id").asText();
                if (!entityId.isBlank()) {
                    updateState(state, false);
                    seen.add(entityId);
                }
            }
            for (HaEntity entity : entities.findAll()) {
                if (!seen.contains(entity.getEntityId())) entity.setAvailable(false);
            }
            lastSync = Instant.now();
            lastError = null;
            log.info("已从 Home Assistant 同步 {} 个实体", seen.size());
        } catch (RuntimeException ex) {
            lastError = ex.getMessage();
            log.warn("Home Assistant 同步失败: {}", ex.getMessage());
        }
    }

    @Transactional
    public void syncDeviceRegistry(JsonNode rows) {
        if (!rows.isArray()) return;
        for (JsonNode row : rows) {
            String id = row.path("id").asText();
            if (id.isBlank()) continue;
            HaDevice device = devices.findById(id).orElseGet(HaDevice::new);
            boolean created = device.getDeviceId() == null;
            device.setDeviceId(id);
            device.setName(firstText(row, "name_by_user", "name", "model", id));
            device.setManufacturer(textOrNull(row, "manufacturer"));
            device.setModel(textOrNull(row, "model"));
            device.setAreaId(textOrNull(row, "area_id"));
            JsonNode identifiers = row.path("identifiers");
            if (identifiers.isArray() && !identifiers.isEmpty() && identifiers.get(0).isArray()) {
                device.setIntegrationSource(identifiers.get(0).path(0).asText(null));
            }
            if (created) device.setPending(true);
            device.setOnline(true);
            device.setLastSeen(Instant.now());
            devices.save(device);
        }
    }

    @Transactional
    public void syncEntityRegistry(JsonNode rows) {
        if (!rows.isArray()) return;
        for (JsonNode row : rows) {
            String entityId = row.path("entity_id").asText();
            if (entityId.isBlank()) continue;
            HaEntity entity = entities.findById(entityId).orElseGet(HaEntity::new);
            boolean created = entity.getEntityId() == null;
            entity.setEntityId(entityId);
            entity.setDomain(domainOf(entityId));
            entity.setName(firstText(row, "name", "original_name", null, entityId));
            entity.setDeviceId(textOrNull(row, "device_id"));
            entity.setAreaId(textOrNull(row, "area_id"));
            entity.setPlatform(textOrNull(row, "platform"));
            entity.setEntityCategory(textOrNull(row, "entity_category"));
            entity.setDeviceClass(firstText(row, "device_class", "original_device_class", null, null));
            if (created) entity.setVisible((row.path("disabled_by").isNull() || row.path("disabled_by").isMissingNode())
                    && !isSecondary(entity.getDomain(), entity.getEntityCategory(), entity.getDeviceClass()));
            entities.save(entity);
        }
    }

    @Transactional
    public void syncAreaRegistry(JsonNode rows) {
        if (!rows.isArray()) return;
        int order = 0;
        for (JsonNode row : rows) {
            String id = row.path("area_id").asText();
            if (id.isBlank()) continue;
            HaArea area = areas.findById(id).orElseGet(HaArea::new);
            area.setAreaId(id);
            area.setName(row.path("name").asText(id));
            area.setSortOrder(order++);
            areas.save(area);
        }
    }

    @Transactional
    public HaEntity updateState(JsonNode state, boolean broadcast) {
        String entityId = state.path("entity_id").asText();
        if (entityId.isBlank()) return null;
        HaEntity entity = entities.findById(entityId).orElseGet(HaEntity::new);
        boolean created = entity.getEntityId() == null;
        Instant incomingTime = parseHaTime(state.path("last_updated").asText(null));
        // 全量同步快照可能比 WebSocket 实时推送旧：丢弃过期快照，防止旧状态覆盖新状态
        if (!created && incomingTime != null && entity.getLastUpdated() != null
                && incomingTime.isBefore(entity.getLastUpdated())) {
            return entity;
        }
        String oldState = entity.getState();
        entity.setEntityId(entityId);
        entity.setDomain(domainOf(entityId));
        JsonNode attributes = state.path("attributes");
        String friendlyName = attributes.path("friendly_name").asText();
        if (created || entity.getName() == null || entity.getName().isBlank()) {
            entity.setName(friendlyName.isBlank() ? entityId : friendlyName);
        }
        entity.setState(state.path("state").asText("unknown"));
        entity.setAvailable(!"unavailable".equals(entity.getState()) && !"unknown".equals(entity.getState()));
        entity.setAttributesJson(attributes.isMissingNode() ? "{}" : attributes.toString());
        entity.setLastUpdated(incomingTime != null ? incomingTime : Instant.now());
        entity = entities.save(entity);
        if (broadcast) {
            broadcaster.broadcast("ha_state", entity);
            automations.onHaState(entityId, oldState, entity.getState(), attributes);
        }
        return entity;
    }

    private static Instant parseHaTime(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return java.time.OffsetDateTime.parse(value).toInstant();
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    public Instant getLastSync() { return lastSync; }
    public String getLastError() { return lastError; }
    public boolean isConfigured() { return api.isConfigured(); }

    /**
     * 是否为次要实体：HA 官方 entity_category 为 config/diagnostic 的实体在官方前端被收进
     * 设备页次要区域，厂商官方 APP 不展示；button/event/text/number 多为内部管道元件。
     * 电池类传感器属于官方 APP 的主展示项，予以保留。
     */
    public static boolean isSecondary(String domain, String entityCategory, String deviceClass) {
        if (entityCategory != null && !entityCategory.isBlank()) {
            boolean battery = deviceClass != null && deviceClass.contains("battery");
            return !(battery && ("sensor".equals(domain) || "binary_sensor".equals(domain)));
        }
        return Set.of("button", "event", "text", "number").contains(domain);
    }

    @Transactional
    public int hideSecondaryEntities() {
        int hidden = 0;
        for (HaEntity entity : entities.findAll()) {
            if (entity.isVisible() && isSecondary(entity.getDomain(), entity.getEntityCategory(), entity.getDeviceClass())) {
                entity.setVisible(false);
                entities.save(entity);
                hidden++;
            }
        }
        return hidden;
    }

    private String domainOf(String entityId) {
        int dot = entityId.indexOf('.');
        return dot > 0 ? entityId.substring(0, dot) : "unknown";
    }

    private String textOrNull(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() || value.asText().isBlank() ? null : value.asText();
    }

    private String firstText(JsonNode node, String a, String b, String c, String fallback) {
        for (String key : new String[]{a, b, c}) {
            if (key == null) continue;
            String value = textOrNull(node, key);
            if (value != null) return value;
        }
        return fallback;
    }
}
