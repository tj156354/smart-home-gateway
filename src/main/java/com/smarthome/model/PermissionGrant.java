package com.smarthome.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@Entity
@NoArgsConstructor
@Table(name = "permission_grants", uniqueConstraints = @UniqueConstraint(
        name = "uk_permission_user_target", columnNames = {"user_id", "target_type", "target_id"}))
public class PermissionGrant {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id")
    private User user;

    @Enumerated(EnumType.STRING)
    @Column(name = "target_type", nullable = false, length = 20)
    private PermissionTarget targetType;

    @Column(name = "target_id", nullable = false, length = 255)
    private String targetId;

    @Column(nullable = false)
    private boolean canView;

    @Column(nullable = false)
    private boolean canControl;
}
