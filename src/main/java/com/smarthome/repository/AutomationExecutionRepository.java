package com.smarthome.repository;

import com.smarthome.model.AutomationExecution;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;

public interface AutomationExecutionRepository extends JpaRepository<AutomationExecution, Long> {
    List<AutomationExecution> findAllByOrderByStartedAtDesc(Pageable pageable);
    List<AutomationExecution> findByRuleIdOrderByStartedAtDesc(Long ruleId, Pageable pageable);
    List<AutomationExecution> findByStatusAndStartedAtAfterOrderByStartedAtDesc(
            String status, Instant startedAt, Pageable pageable);
}
