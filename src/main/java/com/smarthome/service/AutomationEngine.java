package com.smarthome.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarthome.model.*;
import com.smarthome.repository.AutomationExecutionRepository;
import com.smarthome.repository.AutomationRuleRepository;
import com.smarthome.repository.HaEntityRepository;
import com.smarthome.websocket.DeviceStateHandler;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;

@Service
public class AutomationEngine {
    private static final Logger log = LoggerFactory.getLogger(AutomationEngine.class);
    private static final Set<String> ACTION_TYPES = Set.of("HA_SERVICE", "MQTT", "DELAY", "NOTIFICATION");

    private final AutomationRuleRepository rules;
    private final AutomationExecutionRepository executions;
    private final HaEntityRepository entities;
    private final HaApiClient ha;
    private final MqttService mqtt;
    private final DeviceStateHandler broadcaster;
    private final ObjectMapper mapper;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final ConcurrentMap<Long, String> lastTimeRuns = new ConcurrentHashMap<>();

    public AutomationEngine(AutomationRuleRepository rules, AutomationExecutionRepository executions,
                            HaEntityRepository entities, HaApiClient ha, MqttService mqtt,
                            DeviceStateHandler broadcaster, ObjectMapper mapper) {
        this.rules = rules;
        this.executions = executions;
        this.entities = entities;
        this.ha = ha;
        this.mqtt = mqtt;
        this.broadcaster = broadcaster;
        this.mapper = mapper;
    }

    public void onHaState(String entityId, String oldState, String newState, JsonNode attributes) {
        if (Objects.equals(oldState, newState)) return;
        for (AutomationRule rule : rules.findByEnabledTrueAndTriggerType(AutomationTriggerType.HA_STATE)) {
            JsonNode config = readObject(rule.getTriggerConfigJson());
            if (!entityId.equals(config.path("entityId").asText())) continue;
            if (!matchesOptional(config, "from", oldState) || !matchesOptional(config, "to", newState)) continue;
            submit(rule, "ha:" + entityId);
        }
    }

    public void onMqttMessage(String topic, String payload) {
        JsonNode payloadNode = parsePayload(payload);
        for (AutomationRule rule : rules.findByEnabledTrueAndTriggerType(AutomationTriggerType.MQTT)) {
            JsonNode config = readObject(rule.getTriggerConfigJson());
            if (!topicMatches(config.path("topic").asText(), topic)) continue;
            String expectedPayload = config.path("payload").asText("");
            if (!expectedPayload.isBlank() && !expectedPayload.equals(payload)) continue;
            String field = config.path("field").asText("");
            if (!field.isBlank() && !Objects.equals(config.path("value").asText(), payloadNode.path(field).asText())) continue;
            submit(rule, "mqtt:" + topic);
        }
    }

    @Scheduled(cron = "0 * * * * *")
    public void evaluateTimeRules() {
        ZonedDateTime now = ZonedDateTime.now();
        String minuteKey = now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"));
        for (AutomationRule rule : rules.findByEnabledTrueAndTriggerType(AutomationTriggerType.TIME)) {
            JsonNode config = readObject(rule.getTriggerConfigJson());
            if (!now.format(DateTimeFormatter.ofPattern("HH:mm")).equals(config.path("time").asText())) continue;
            if (!matchesDay(config.path("days"), now.getDayOfWeek().getValue())) continue;
            if (minuteKey.equals(lastTimeRuns.put(rule.getId(), minuteKey))) continue;
            submit(rule, "time:" + minuteKey);
        }
    }

    public AutomationExecution executeNow(Long ruleId, String triggeredBy) {
        AutomationRule rule = rules.findById(ruleId).orElseThrow(() -> new NoSuchElementException("自动化规则不存在"));
        return execute(rule, triggeredBy);
    }

    private void submit(AutomationRule rule, String source) {
        executor.submit(() -> execute(rule, source));
    }

    private AutomationExecution execute(AutomationRule rule, String source) {
        AutomationExecution execution = new AutomationExecution();
        execution.setRuleId(rule.getId());
        execution.setRuleName(rule.getName());
        execution.setTriggeredBy(source);
        execution.setStatus("RUNNING");
        execution = executions.save(execution);
        try {
            if (!conditionsMatch(rule.getConditionsJson())) {
                execution.setStatus("SKIPPED");
                execution.setDetail("条件未满足");
            } else {
                JsonNode actions = mapper.readTree(rule.getActionsJson());
                if (rule.getExecutionMode() == AutomationExecutionMode.PARALLEL) {
                    List<CompletableFuture<Void>> futures = new ArrayList<>();
                    for (JsonNode action : actions) {
                        futures.add(CompletableFuture.runAsync(() -> executeAction(action), executor));
                    }
                    CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
                } else {
                    for (JsonNode action : actions) executeAction(action);
                }
                execution.setStatus("SUCCESS");
                execution.setDetail("已执行 " + actions.size() + " 个动作");
                rule.setLastRunAt(Instant.now());
                rules.save(rule);
            }
        } catch (Exception ex) {
            execution.setStatus("FAILED");
            execution.setDetail(rootMessage(ex));
            log.warn("自动化执行失败: rule={}, error={}", rule.getId(), rootMessage(ex));
        }
        execution.setFinishedAt(Instant.now());
        execution = executions.save(execution);
        broadcaster.broadcast("automation_execution", execution);
        return execution;
    }

    private boolean conditionsMatch(String json) {
        try {
            JsonNode conditions = mapper.readTree(json);
            for (JsonNode condition : conditions) {
                String type = condition.path("type").asText();
                if ("HA_STATE".equals(type)) {
                    String entityId = condition.path("entityId").asText();
                    String expected = condition.path("state").asText();
                    if (entities.findById(entityId).map(HaEntity::getState).filter(expected::equals).isEmpty()) return false;
                } else {
                    throw new IllegalArgumentException("不支持的条件类型: " + type);
                }
            }
            return true;
        } catch (Exception ex) {
            throw new IllegalArgumentException("条件配置无效", ex);
        }
    }

    private void executeAction(JsonNode action) {
        String type = action.path("type").asText();
        if (!ACTION_TYPES.contains(type)) throw new IllegalArgumentException("不支持的动作类型: " + type);
        switch (type) {
            case "HA_SERVICE" -> {
                String domain = required(action, "domain");
                String service = required(action, "service");
                Map<String, Object> data = mapper.convertValue(action.path("data"), Map.class);
                ha.callService(domain, service, data);
            }
            case "MQTT" -> mqtt.publish(required(action, "topic"), action.path("payload"));
            case "DELAY" -> {
                long milliseconds = Math.max(0, Math.min(action.path("milliseconds").asLong(1000), 300_000));
                try {
                    Thread.sleep(milliseconds);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("延时动作被中断", ex);
                }
            }
            case "NOTIFICATION" -> broadcaster.broadcast("notification", Map.of(
                    "title", action.path("title").asText("智能家居"),
                    "message", required(action, "message")));
            default -> throw new IllegalArgumentException("不支持的动作类型: " + type);
        }
    }

    private JsonNode readObject(String json) {
        try {
            JsonNode node = mapper.readTree(json);
            return node != null && node.isObject() ? node : mapper.createObjectNode();
        } catch (Exception ex) {
            return mapper.createObjectNode();
        }
    }

    private JsonNode parsePayload(String payload) {
        try {
            return mapper.readTree(payload);
        } catch (Exception ex) {
            return mapper.createObjectNode();
        }
    }

    private boolean matchesOptional(JsonNode config, String field, String actual) {
        String expected = config.path(field).asText("");
        return expected.isBlank() || Objects.equals(expected, actual);
    }

    private boolean matchesDay(JsonNode days, int day) {
        if (!days.isArray() || days.isEmpty()) return true;
        for (JsonNode item : days) if (item.asInt() == day) return true;
        return false;
    }

    private boolean topicMatches(String pattern, String topic) {
        if (pattern.isBlank()) return false;
        String[] p = pattern.split("/", -1);
        String[] t = topic.split("/", -1);
        for (int i = 0; i < p.length; i++) {
            if ("#".equals(p[i])) return true;
            if (i >= t.length || !("+".equals(p[i]) || p[i].equals(t[i]))) return false;
        }
        return p.length == t.length;
    }

    private String required(JsonNode node, String field) {
        String value = node.path(field).asText();
        if (value.isBlank()) throw new IllegalArgumentException("动作缺少字段: " + field);
        return value;
    }

    private String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null) current = current.getCause();
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }

    @PreDestroy
    public void close() {
        executor.shutdownNow();
    }
}
