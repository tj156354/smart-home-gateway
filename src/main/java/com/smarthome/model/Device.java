package com.smarthome.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 设备实体 - 持久化到数据库
 */
@Data
@Entity
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table(name = "devices")
public class Device {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 设备在Zigbee2MQTT中的友好名称（唯一标识） */
    @Column(nullable = false, unique = true)
    private String ieeeAddress;

    /** 用户自定义的设备名称 */
    @Column(nullable = false)
    private String friendlyName;

    /** 设备类型 */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private DeviceType deviceType;

    /** 设备所在房间/区域 */
    private String room;

    /** 设备是否在线 */
    @Builder.Default
    @Column(nullable = false)
    private Boolean online = false;

    /** 当前状态JSON（冗余存储最新状态） */
    @Column(columnDefinition = "TEXT")
    private String lastStateJson;

    /** 设备制造商 */
    private String manufacturer;

    /** 设备型号 */
    private String model;

    /** 最后活跃时间 */
    private LocalDateTime lastSeen;

    /** 创建时间 */
    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;

    /** 更新时间 */
    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
