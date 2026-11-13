package com.smarthome.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarthome.model.AutomationExecutionMode;
import com.smarthome.model.AutomationRule;
import com.smarthome.model.AutomationTriggerType;
import com.smarthome.repository.AutomationExecutionRepository;
import com.smarthome.repository.AutomationRuleRepository;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AutomationServiceTest {
    private final AutomationRuleRepository rules = mock(AutomationRuleRepository.class);
    private final AutomationService service = new AutomationService(rules,
            mock(AutomationExecutionRepository.class), mock(AutomationEngine.class), new ObjectMapper());

    @Test
    void savesValidManualScene() {
        when(rules.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        AutomationRule input = rule("回家模式", AutomationTriggerType.MANUAL, "{}",
                "[{\"type\":\"HA_SERVICE\",\"domain\":\"light\",\"service\":\"turn_on\",\"data\":{}}]");

        AutomationRule saved = service.save(null, input, "owner");

        assertThat(saved.getName()).isEqualTo("回家模式");
        assertThat(saved.getCreatedBy()).isEqualTo("owner");
        assertThat(saved.getActionsJson()).contains("HA_SERVICE");
    }

    @Test
    void rejectsTimeTriggerWithoutValidTime() {
        AutomationRule input = rule("错误时间", AutomationTriggerType.TIME, "{\"time\":\"25:61\"}",
                "[{\"type\":\"NOTIFICATION\",\"message\":\"test\"}]");

        assertThatThrownBy(() -> service.save(null, input, "owner"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("HH:mm");
    }

    private AutomationRule rule(String name, AutomationTriggerType type, String trigger, String actions) {
        AutomationRule rule = new AutomationRule();
        rule.setName(name);
        rule.setEnabled(true);
        rule.setTriggerType(type);
        rule.setTriggerConfigJson(trigger);
        rule.setConditionsJson("[]");
        rule.setExecutionMode(AutomationExecutionMode.SEQUENTIAL);
        rule.setActionsJson(actions);
        return rule;
    }
}
