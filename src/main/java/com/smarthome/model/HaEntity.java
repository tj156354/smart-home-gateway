package com.smarthome.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Getter
@Setter
@Entity
@NoArgsConstructor
@Table(name = "ha_entities", indexes = {
        @Index(name = "idx_ha_entity_device", columnList = "deviceId"),
        @Index(name = "idx_ha_entity_domain", columnList = "domain")
})
public class HaEntity {
    @Id
    @Column(length = 255)
    private String entityId;

    @Column(nullable = false, length = 64)
    private String domain;

    @Column(nullable = false, length = 180)
    private String name;

    private String deviceId;
    private String areaId;
    private String platform;

    /** HA 官方实体分类：config/diagnostic 为次要实体，官方前端与厂商 APP 均不作为主功能展示 */
    private String entityCategory;
    private String deviceClass;

    @Column(length = 255)
    private String state;

    @Lob
    @Column(columnDefinition = "TEXT")
    private String attributesJson = "{}";

    @Column(nullable = false)
    private boolean available = true;

    @Column(nullable = false)
    private boolean visible = true;

    @Column(nullable = false)
    private boolean favorite;

    private String displayName;
    private String widgetType;
    private Integer sortOrder = 0;

    @Column(nullable = false)
    private boolean confirmationRequired;

    private Instant lastUpdated;
}
