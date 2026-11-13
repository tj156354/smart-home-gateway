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
@Table(name = "audit_logs", indexes = @Index(name = "idx_audit_time", columnList = "createdAt"))
public class AuditLog {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 64)
    private String username;

    @Column(nullable = false, length = 64)
    private String action;

    @Column(length = 255)
    private String target;

    @Lob
    @Column(columnDefinition = "TEXT")
    private String detail;

    @Column(nullable = false)
    private boolean success;

    @Column(nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
