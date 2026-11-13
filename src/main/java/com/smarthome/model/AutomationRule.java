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
@Table(name = "automation_rules", indexes = {
        @Index(name = "idx_automation_enabled_trigger", columnList = "enabled,trigger_type")
})
public class AutomationRule {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(length = 500)
    private String description;

    @Column(nullable = false)
    private boolean enabled = true;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_type", nullable = false, length = 20)
    private AutomationTriggerType triggerType;

    @Lob
    @Column(nullable = false, columnDefinition = "TEXT")
    private String triggerConfigJson = "{}";

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private AutomationExecutionMode executionMode = AutomationExecutionMode.SEQUENTIAL;

    @Lob
    @Column(nullable = false, columnDefinition = "TEXT")
    private String conditionsJson = "[]";

    @Lob
    @Column(nullable = false, columnDefinition = "TEXT")
    private String actionsJson = "[]";

    @Column(nullable = false, length = 64)
    private String createdBy;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    private Instant lastRunAt;

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
        updatedAt = createdAt;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }
}
