package com.smarthome.controller;

import com.smarthome.model.Device;
import com.smarthome.model.DeviceState;
import com.smarthome.model.DeviceType;
import com.smarthome.service.DeviceService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 设备控制REST API
 */
@RestController
@RequestMapping("/api/devices")
@PreAuthorize("hasAnyRole('MASTER','ADMIN')")
public class DeviceController {

    private final DeviceService deviceService;

    public DeviceController(DeviceService deviceService) {
        this.deviceService = deviceService;
    }

    /**
     * 获取所有设备列表
     */
    @GetMapping
    public ResponseEntity<List<Device>> getAllDevices() {
        return ResponseEntity.ok(deviceService.getAllDevices());
    }

    /**
     * 获取单个设备信息
     */
    @GetMapping("/{id}")
    public ResponseEntity<Device> getDevice(@PathVariable Long id) {
        return deviceService.getDevice(id)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    /**
     * 获取设备当前状态
     */
    @GetMapping("/{id}/state")
    public ResponseEntity<DeviceState> getDeviceState(@PathVariable Long id) {
        DeviceState state = deviceService.getDeviceState(id);
        if (state == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(state);
    }

    /**
     * 控制设备（开/关/调节）
     * 示例请求体:
     * - 开关: {"state": "ON"} 或 {"state": "OFF"}
     * - 调光: {"brightness": 128}
     * - 窗帘: {"position": 50}
     */
    @PostMapping("/{id}/control")
    public ResponseEntity<Map<String, String>> controlDevice(
            @PathVariable Long id,
            @RequestBody Map<String, Object> command) {
        try {
            deviceService.controlDevice(id, command);
            return ResponseEntity.ok(Map.of("status", "success", "message", "指令已发送"));
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(Map.of("status", "error", "message", e.getMessage()));
        }
    }

    /**
     * 开启配对模式（允许新设备加入网络）
     */
    @PostMapping("/pair")
    public ResponseEntity<Map<String, String>> startPairing(
            @RequestParam(defaultValue = "120") int duration) {
        deviceService.startPairing(duration);
        return ResponseEntity.ok(Map.of("status", "success", "message", "配对模式已开启 " + duration + "秒"));
    }

    /**
     * 关闭配对模式
     */
    @DeleteMapping("/pair")
    public ResponseEntity<Map<String, String>> stopPairing() {
        deviceService.stopPairing();
        return ResponseEntity.ok(Map.of("status", "success", "message", "配对模式已关闭"));
    }

    /**
     * 按房间筛选设备
     */
    @GetMapping("/room/{room}")
    public ResponseEntity<List<Device>> getDevicesByRoom(@PathVariable String room) {
        return ResponseEntity.ok(deviceService.getDevicesByRoom(room));
    }

    /**
     * 按类型筛选设备
     */
    @GetMapping("/type/{type}")
    public ResponseEntity<List<Device>> getDevicesByType(@PathVariable DeviceType type) {
        return ResponseEntity.ok(deviceService.getDevicesByType(type));
    }

    /**
     * 获取所有在线设备
     */
    @GetMapping("/online")
    public ResponseEntity<List<Device>> getOnlineDevices() {
        return ResponseEntity.ok(deviceService.getOnlineDevices());
    }

    /**
     * 更新设备信息（名称、房间、类型）
     */
    @PutMapping("/{id}")
    public ResponseEntity<Device> updateDevice(
            @PathVariable Long id,
            @RequestBody Map<String, String> updates) {
        try {
            Device device = deviceService.updateDevice(id,
                    updates.get("friendlyName"),
                    updates.get("room"),
                    updates.containsKey("deviceType") ? DeviceType.valueOf(updates.get("deviceType")) : null);
            return ResponseEntity.ok(device);
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().build();
        }
    }
}
