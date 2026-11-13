package com.smarthome.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarthome.model.Device;
import com.smarthome.model.DeviceState;
import com.smarthome.model.DeviceType;
import com.smarthome.repository.DeviceRepository;
import com.smarthome.websocket.DeviceStateHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.integration.annotation.ServiceActivator;
import org.springframework.messaging.Message;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * Zigbee2MQTT消息解析服务
 * 订阅来自Zigbee2MQTT的MQTT消息，解析设备状态并更新数据库
 */
@Service
public class Zigbee2MqttService {

    private static final Logger log = LoggerFactory.getLogger(Zigbee2MqttService.class);

    private final DeviceRepository deviceRepository;
    private final DeviceStateHandler deviceStateHandler;
    private final ObjectMapper objectMapper;
    private final AutomationEngine automations;

    public Zigbee2MqttService(DeviceRepository deviceRepository,
                              DeviceStateHandler deviceStateHandler,
                              ObjectMapper objectMapper,
                              AutomationEngine automations) {
        this.deviceRepository = deviceRepository;
        this.deviceStateHandler = deviceStateHandler;
        this.objectMapper = objectMapper;
        this.automations = automations;
    }

    /**
     * 处理从MQTT接收到的所有消息
     */
    @ServiceActivator(inputChannel = "mqttInputChannel")
    public void handleMqttMessage(Message<?> message) {
        try {
            String topic = (String) message.getHeaders().get("mqtt_receivedTopic");
            String payload = message.getPayload().toString();

            if (topic == null) return;

            // 过滤过大的消息（如definitions、extensions等）
            if (payload.length() > 50000) {
                log.debug("跳过过大消息: topic={}, size={}", topic, payload.length());
                return;
            }

            log.debug("收到MQTT消息: topic={}", topic);

            if (topic.contains("/bridge/")) {
                handleBridgeMessage(topic, payload);
            } else {
                handleDeviceMessage(topic, payload);
            }
            if (!topic.endsWith("/set") && !topic.endsWith("/get")) {
                automations.onMqttMessage(topic, payload);
            }
        } catch (Exception e) {
            log.warn("处理MQTT消息异常(已忽略): {}", e.getMessage());
        }
    }

    /**
     * 处理桥接消息（设备列表、配对状态等）
     */
    private void handleBridgeMessage(String topic, String payload) throws JsonProcessingException {
        if (topic.endsWith("/bridge/devices")) {
            // Zigbee2MQTT启动时推送所有设备列表
            JsonNode devices = objectMapper.readTree(payload);
            if (devices.isArray()) {
                for (JsonNode deviceNode : devices) {
                    registerDevice(deviceNode);
                }
                log.info("已同步 {} 个设备信息", devices.size());
            }
        } else if (topic.endsWith("/bridge/state")) {
            log.info("Zigbee2MQTT桥接状态: {}", payload);
        } else if (topic.endsWith("/bridge/event")) {
            JsonNode event = objectMapper.readTree(payload);
            String type = event.path("type").asText();
            if ("device_joined".equals(type) || "device_announce".equals(type)) {
                log.info("新设备加入网络: {}", event.path("data").path("friendly_name").asText());
            }
        }
    }

    /**
     * 处理设备状态消息
     */
    private void handleDeviceMessage(String topic, String payload) throws JsonProcessingException {
        // topic格式: zigbee2mqtt/{device_friendly_name}
        String[] parts = topic.split("/");
        if (parts.length < 2) return;

        String deviceName = parts[parts.length - 1];

        // 忽略set/get后缀的topic
        if ("set".equals(deviceName) || "get".equals(deviceName)) return;

        // 解析状态
        DeviceState state = objectMapper.readValue(payload, DeviceState.class);

        // 更新数据库中设备的最新状态
        deviceRepository.findByFriendlyName(deviceName).ifPresent(device -> {
            device.setLastStateJson(payload);
            device.setLastSeen(LocalDateTime.now());
            device.setOnline(true);
            deviceRepository.save(device);

            // 通过WebSocket推送给前端
            deviceStateHandler.broadcastDeviceState(device.getId(), deviceName, state);
            log.debug("设备状态更新: {} -> {}", deviceName, payload);
        });
    }

    /**
     * 注册/更新设备信息
     */
    private void registerDevice(JsonNode deviceNode) {
        String ieeeAddress = deviceNode.path("ieee_address").asText();
        String friendlyName = deviceNode.path("friendly_name").asText();
        String type = deviceNode.path("type").asText();

        // 忽略协调器本身
        if ("Coordinator".equals(type)) return;

        Device device = deviceRepository.findByIeeeAddress(ieeeAddress)
                .orElse(Device.builder()
                        .ieeeAddress(ieeeAddress)
                        .friendlyName(friendlyName)
                        .deviceType(guessDeviceType(deviceNode))
                        .online(false)
                        .build());

        // 更新设备信息
        device.setFriendlyName(friendlyName);
        JsonNode definition = deviceNode.path("definition");
        if (!definition.isMissingNode()) {
            device.setManufacturer(definition.path("vendor").asText(null));
            device.setModel(definition.path("model").asText(null));
        }

        deviceRepository.save(device);
    }

    /**
     * 根据设备描述推测设备类型
     */
    private DeviceType guessDeviceType(JsonNode deviceNode) {
        String description = deviceNode.path("definition").path("description").asText("").toLowerCase();
        String model = deviceNode.path("definition").path("model").asText("").toLowerCase();

        if (description.contains("switch") || model.contains("mini")) {
            return DeviceType.SWITCH;
        } else if (description.contains("socket") || description.contains("plug") || description.contains("outlet")) {
            return DeviceType.SOCKET;
        } else if (description.contains("light") || description.contains("bulb")) {
            return DeviceType.LIGHT;
        } else if (description.contains("curtain") || description.contains("cover")) {
            return DeviceType.CURTAIN;
        } else if (description.contains("sensor")) {
            return DeviceType.SENSOR;
        }
        return DeviceType.OTHER;
    }
}
