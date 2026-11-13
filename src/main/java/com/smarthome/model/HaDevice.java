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
@Table(name = "ha_devices")
public class HaDevice {
    @Id
    @Column(length = 64)
    private String deviceId;

    @Column(nullable = false, length = 160)
    private String name;

    private String manufacturer;
    private String model;
    private String areaId;
    private String integrationSource;

    @Column(nullable = false)
    private boolean pending = true;

    @Column(nullable = false)
    private boolean online = true;

    private Instant lastSeen;
}
