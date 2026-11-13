package com.smarthome.repository;

import com.smarthome.model.PermissionGrant;
import com.smarthome.model.PermissionTarget;
import com.smarthome.model.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface PermissionGrantRepository extends JpaRepository<PermissionGrant, Long> {
    List<PermissionGrant> findByUser(User user);
    Optional<PermissionGrant> findByUserAndTargetTypeAndTargetId(User user, PermissionTarget type, String targetId);
    void deleteByUser(User user);
}
