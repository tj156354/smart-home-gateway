package com.smarthome.repository;

import com.smarthome.model.AuditLog;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {
    List<AuditLog> findAllByOrderByCreatedAtDesc(Pageable pageable);
    List<AuditLog> findByUsernameAndActionAndSuccessTrueOrderByCreatedAtDesc(
            String username, String action, Pageable pageable);
}
