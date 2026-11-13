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
@Table(name = "shared_folders")
public class SharedFolder {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 60, unique = true)
    private String name;

    @Column(nullable = false)
    private Integer sortOrder = 0;

    @Column(length = 64)
    private String createdBy;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();
}
