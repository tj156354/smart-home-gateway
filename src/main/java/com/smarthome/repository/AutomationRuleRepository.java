package com.smarthome.repository;

import com.smarthome.model.AutomationRule;
import com.smarthome.model.AutomationTriggerType;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AutomationRuleRepository extends JpaRepository<AutomationRule, Long> {
    List<AutomationRule> findAllByOrderByNameAsc();
    List<AutomationRule> findByEnabledTrueAndTriggerType(AutomationTriggerType triggerType);
}
