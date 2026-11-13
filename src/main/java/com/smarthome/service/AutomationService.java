package com.smarthome.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarthome.model.*;
import com.smarthome.repository.AutomationExecutionRepository;
import com.smarthome.repository.AutomationRuleRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;

@Service
public class AutomationService {
    private static final Set<String> ACTION_TYPES = Set.of("HA_SERVICE", "MQTT", "DELAY", "NOTIFICATION");
    private final AutomationRuleRepository rules;
    private final AutomationExecutionRepository executions;
    private final AutomationEngine engine;
    private final ObjectMapper mapper;

    public AutomationService(AutomationRuleRepository rules, AutomationExecutionRepository executions,
                             AutomationEngine engine, ObjectMapper mapper) {
        this.rules = rules;
        this.executions = executions;
        this.engine = engine;
        this.mapper = mapper;
    }

    public List<AutomationRule> list() {
        return rules.findAllByOrderByNameAsc();
    }

    public AutomationRule get(Long id) {
        return rules.findById(id).orElseThrow(() -> new NoSuchElementException("自动化规则不存在"));
    }

    public AutomationRule save(Long id, AutomationRule input, String username) {
        validate(input);
        AutomationRule target = id == null ? new AutomationRule() : get(id);
        target.setName(input.getName().trim());
        target.setDescription(blankToNull(input.getDescription()));
        target.setEnabled(input.isEnabled());
        target.setTriggerType(input.getTriggerType());
        target.setTriggerConfigJson(normalizeObject(input.getTriggerConfigJson()));
        target.setConditionsJson(normalizeArray(input.getConditionsJson()));
        target.setExecutionMode(input.getExecutionMode() == null
                ? AutomationExecutionMode.SEQUENTIAL : input.getExecutionMode());
        target.setActionsJson(normalizeArray(input.getActionsJson()));
        if (target.getCreatedBy() == null) target.setCreatedBy(username);
        return rules.save(target);
    }

    public AutomationRule duplicate(Long id, String username) {
        AutomationRule source = get(id);
        AutomationRule copy = new AutomationRule();
        copy.setName(source.getName() + " 副本");
        copy.setDescription(source.getDescription());
        copy.setEnabled(false);
        copy.setTriggerType(source.getTriggerType());
        copy.setTriggerConfigJson(source.getTriggerConfigJson());
        copy.setConditionsJson(source.getConditionsJson());
        copy.setExecutionMode(source.getExecutionMode());
        copy.setActionsJson(source.getActionsJson());
        copy.setCreatedBy(username);
        return rules.save(copy);
    }

    public void delete(Long id) {
        if (!rules.existsById(id)) throw new NoSuchElementException("自动化规则不存在");
        rules.deleteById(id);
    }

    public AutomationExecution run(Long id, String username) {
        return engine.executeNow(id, "user:" + username);
    }

    public List<AutomationExecution> executions(Long ruleId, int limit) {
        PageRequest page = PageRequest.of(0, Math.max(1, Math.min(limit, 200)));
        return ruleId == null ? executions.findAllByOrderByStartedAtDesc(page)
                : executions.findByRuleIdOrderByStartedAtDesc(ruleId, page);
    }

    private void validate(AutomationRule rule) {
        if (rule.getName() == null || rule.getName().isBlank() || rule.getName().length() > 120) {
            throw new IllegalArgumentException("规则名称长度需为 1-120 个字符");
        }
        if (rule.getTriggerType() == null) throw new IllegalArgumentException("必须选择触发器类型");
        JsonNode trigger = parse(rule.getTriggerConfigJson(), false, "触发器配置");
        if (rule.getTriggerType() == AutomationTriggerType.HA_STATE && trigger.path("entityId").asText().isBlank()) {
            throw new IllegalArgumentException("HA 状态触发器必须选择实体");
        }
        if (rule.getTriggerType() == AutomationTriggerType.MQTT && trigger.path("topic").asText().isBlank()) {
            throw new IllegalArgumentException("MQTT 触发器必须填写 topic");
        }
        if (rule.getTriggerType() == AutomationTriggerType.TIME
                && !trigger.path("time").asText().matches("(?:[01]\\d|2[0-3]):[0-5]\\d")) {
            throw new IllegalArgumentException("时间触发器格式必须为 HH:mm");
        }
        parse(rule.getConditionsJson(), true, "条件配置");
        JsonNode actions = parse(rule.getActionsJson(), true, "动作配置");
        if (actions.isEmpty()) throw new IllegalArgumentException("至少需要一个动作");
        for (JsonNode action : actions) {
            if (!ACTION_TYPES.contains(action.path("type").asText())) {
                throw new IllegalArgumentException("不支持的动作类型: " + action.path("type").asText());
            }
        }
    }

    private JsonNode parse(String json, boolean array, String label) {
        try {
            JsonNode node = mapper.readTree(json == null || json.isBlank() ? (array ? "[]" : "{}") : json);
            if (node == null || (array && !node.isArray()) || (!array && !node.isObject())) {
                throw new IllegalArgumentException(label + "格式不正确");
            }
            return node;
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException(label + "不是有效 JSON", ex);
        }
    }

    private String normalizeObject(String json) {
        return parse(json, false, "触发器配置").toString();
    }

    private String normalizeArray(String json) {
        return parse(json, true, "列表配置").toString();
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
