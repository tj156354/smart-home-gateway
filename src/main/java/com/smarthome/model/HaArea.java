package com.smarthome.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@Entity
@NoArgsConstructor
@Table(name = "ha_areas")
public class HaArea {
    @Id
    @Column(length = 64)
    private String areaId;

    @Column(nullable = false, length = 128)
    private String name;

    private int sortOrder;
}
