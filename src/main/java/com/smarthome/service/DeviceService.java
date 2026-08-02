package com.smarthome.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarthome.model.Device;
import com.smarthome.model.DeviceState;
import com.smarthome.model.DeviceType;
import com.smarthome.repository.DeviceRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 设备管理服务 - 业务逻辑层
 */
@Service
public class DeviceService {

    private static final Logger log = LoggerFactory.getLogger(DeviceService.class);

    private final DeviceRepository deviceRepository;
    private final MqttService mqttService;
    private final ObjectMapper objectMapper;

    public DeviceService(DeviceRepository deviceRepository, MqttService mqttService, ObjectMapper objectMapper) {
        this.deviceRepository = deviceRepository;
        this.mqttService = mqttService;
        this.objectMapper = objectMapper;
    }

    public List<Device> getAllDevices() {
        return deviceRepository.findAll();
    }

    public Optional<Device> getDevice(Long id) {
        return deviceRepository.findById(id);
    }

    public List<Device> getDevicesByRoom(String room) {
        return deviceRepository.findByRoom(room);
    }

    public List<Device> getDevicesByType(DeviceType type) {
        return deviceRepository.findByDeviceType(type);
    }

    public List<Device> getOnlineDevices() {
        return deviceRepository.findByOnlineTrue();
    }

    /**
     * 控制设备 - 开/关
     */
    public void controlDevice(Long deviceId, Map<String, Object> command) {
        deviceRepository.findById(deviceId).ifPresentOrElse(device -> {
            mqttService.publishToDevice(device.getFriendlyName(), command);
            log.info("控制设备: {} -> {}", device.getFriendlyName(), command);
        }, () -> {
            log.warn("设备不存在: id={}", deviceId);
            throw new RuntimeException("设备不存在: " + deviceId);
        });
    }

    /**
     * 开启配对模式
     */
    public void startPairing(int durationSeconds) {
        mqttService.permitJoin(durationSeconds > 0 ? durationSeconds : 120);
    }

    /**
     * 关闭配对模式
     */
    public void stopPairing() {
        mqttService.permitJoin(0);
    }

    /**
     * 更新设备信息（名称、房间等）
     */
    public Device updateDevice(Long id, String friendlyName, String room, DeviceType deviceType) {
        return deviceRepository.findById(id).map(device -> {
            if (friendlyName != null) device.setFriendlyName(friendlyName);
            if (room != null) device.setRoom(room);
            if (deviceType != null) device.setDeviceType(deviceType);
            return deviceRepository.save(device);
        }).orElseThrow(() -> new RuntimeException("设备不存在: " + id));
    }

    /**
     * 获取设备当前状态
     */
    public DeviceState getDeviceState(Long id) {
        return deviceRepository.findById(id).map(device -> {
            String json = device.getLastStateJson();
            if (json != null) {
                try {
                    return objectMapper.readValue(json, DeviceState.class);
                } catch (JsonProcessingException e) {
                    log.error("解析设备状态JSON失败: {}", e.getMessage());
                }
            }
            return new DeviceState();
        }).orElse(null);
    }
}
