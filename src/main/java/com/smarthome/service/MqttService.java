package com.smarthome.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarthome.config.MqttConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.integration.mqtt.outbound.Mqttv5PahoMessageHandler;
import org.springframework.integration.mqtt.support.MqttHeaders;
import org.springframework.integration.support.MessageBuilder;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHandler;
import org.springframework.stereotype.Service;

/**
 * MQTT服务 - 负责向Zigbee2MQTT发送控制指令
 */
@Service
public class MqttService {

    private static final Logger log = LoggerFactory.getLogger(MqttService.class);

    private final MessageHandler mqttOutboundHandler;
    private final MqttConfig mqttConfig;
    private final ObjectMapper objectMapper;

    public MqttService(MessageHandler mqttOutboundHandler, MqttConfig mqttConfig, ObjectMapper objectMapper) {
        this.mqttOutboundHandler = mqttOutboundHandler;
        this.mqttConfig = mqttConfig;
        this.objectMapper = objectMapper;
    }

    /**
     * 向指定设备发送控制指令
     *
     * @param deviceName Zigbee2MQTT中的设备友好名称
     * @param payload    控制指令JSON，如 {"state": "ON"} 或 {"state": "OFF"}
     */
    public void publishToDevice(String deviceName, Object payload) {
        try {
            String topic = mqttConfig.getTopicPrefix() + "/" + deviceName + "/set";
            String jsonPayload = objectMapper.writeValueAsString(payload);

            Message<String> message = MessageBuilder.withPayload(jsonPayload)
                    .setHeader(MqttHeaders.TOPIC, topic)
                    .setHeader(MqttHeaders.QOS, 1)
                    .build();

            mqttOutboundHandler.handleMessage(message);
            log.info("已发送指令到设备 [{}]: {}", deviceName, jsonPayload);
        } catch (Exception e) {
            log.error("发送MQTT消息失败: device={}, error={}", deviceName, e.getMessage(), e);
        }
    }

    /**
     * 发布自定义 MQTT 消息，供自动化动作使用。
     */
    public void publish(String topic, Object payload) {
        if (topic == null || topic.isBlank()) throw new IllegalArgumentException("MQTT topic 不能为空");
        try {
            String body;
            if (payload instanceof String text) {
                body = text;
            } else if (payload instanceof com.fasterxml.jackson.databind.JsonNode node && node.isTextual()) {
                body = node.asText();
            } else {
                body = objectMapper.writeValueAsString(payload);
            }
            Message<String> message = MessageBuilder.withPayload(body)
                    .setHeader(MqttHeaders.TOPIC, topic)
                    .setHeader(MqttHeaders.QOS, 1)
                    .build();
            mqttOutboundHandler.handleMessage(message);
            log.info("已发布 MQTT 消息: topic={}", topic);
        } catch (Exception ex) {
            throw new IllegalStateException("发送 MQTT 消息失败", ex);
        }
    }

    /**
     * 请求设备上报当前状态
     */
    public void requestDeviceState(String deviceName) {
        try {
            String topic = mqttConfig.getTopicPrefix() + "/" + deviceName + "/get";
            String payload = "{\"state\": \"\"}";

            Message<String> message = MessageBuilder.withPayload(payload)
                    .setHeader(MqttHeaders.TOPIC, topic)
                    .setHeader(MqttHeaders.QOS, 1)
                    .build();

            mqttOutboundHandler.handleMessage(message);
            log.debug("已请求设备 [{}] 上报状态", deviceName);
        } catch (Exception e) {
            log.error("请求设备状态失败: device={}, error={}", deviceName, e.getMessage(), e);
        }
    }

    /**
     * 开启Zigbee2MQTT配对模式（允许新设备加入）
     *
     * @param durationSeconds 配对模式持续时间（秒），0表示关闭
     */
    public void permitJoin(int durationSeconds) {
        try {
            String topic = mqttConfig.getTopicPrefix() + "/bridge/request/permit_join";
            String payload = String.format("{\"value\": %s, \"time\": %d}",
                    durationSeconds > 0 ? "true" : "false", durationSeconds);

            Message<String> message = MessageBuilder.withPayload(payload)
                    .setHeader(MqttHeaders.TOPIC, topic)
                    .setHeader(MqttHeaders.QOS, 1)
                    .build();

            mqttOutboundHandler.handleMessage(message);
            log.info("配对模式: {} ({}秒)", durationSeconds > 0 ? "开启" : "关闭", durationSeconds);
        } catch (Exception e) {
            log.error("设置配对模式失败: {}", e.getMessage(), e);
        }
    }
}
