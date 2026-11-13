package com.smarthome.service;

import com.smarthome.model.*;
import com.smarthome.repository.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Stream;

@Service
public class ConfigBackupService {
    private static final int FORMAT_VERSION = 1;
    private static final DateTimeFormatter BACKUP_TIME = DateTimeFormatter
            .ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC);

    private final HaEntityRepository entities;
    private final TreeNodeRepository nodes;
    private final AutomationRuleRepository rules;
    private final PermissionGrantRepository grants;
    private final UserRepository users;
    private final AutomationService automations;
    private final DataSource dataSource;
    private final Path backupDirectory;
    private final boolean scheduledBackupEnabled;
    private final int retention;

    public ConfigBackupService(HaEntityRepository entities, TreeNodeRepository nodes,
                               AutomationRuleRepository rules, PermissionGrantRepository grants,
                               UserRepository users, AutomationService automations, DataSource dataSource,
                               @Value("${backup.directory:./data/backups}") String backupDirectory,
                               @Value("${backup.database.enabled:true}") boolean scheduledBackupEnabled,
                               @Value("${backup.retention:7}") int retention) {
        this.entities = entities;
        this.nodes = nodes;
        this.rules = rules;
        this.grants = grants;
        this.users = users;
        this.automations = automations;
        this.dataSource = dataSource;
        this.backupDirectory = Path.of(backupDirectory).toAbsolutePath().normalize();
        this.scheduledBackupEnabled = scheduledBackupEnabled;
        this.retention = Math.max(1, Math.min(retention, 30));
    }

    @Transactional(readOnly = true)
    public ConfigSnapshot exportConfig() {
        List<PresentationSnapshot> presentations = entities.findAll().stream()
                .map(entity -> new PresentationSnapshot(entity.getEntityId(), entity.isVisible(),
                        entity.isFavorite(), entity.getDisplayName(), entity.getWidgetType(),
                        entity.getSortOrder(), entity.isConfirmationRequired()))
                .toList();
        List<TreeSnapshot> tree = nodes.findAllByOrderByParentIdAscSortOrderAscNameAsc().stream()
                .map(node -> new TreeSnapshot(node.getId(), node.getParentId(), node.getName(),
                        node.getNodeType(), node.getIcon(), node.getDeviceId(), node.getEntityId(),
                        node.getSortOrder()))
                .toList();
        List<RuleSnapshot> automationRules = rules.findAllByOrderByNameAsc().stream()
                .map(rule -> new RuleSnapshot(rule.getId(), rule.getName(), rule.getDescription(),
                        rule.isEnabled(), rule.getTriggerType(), rule.getTriggerConfigJson(),
                        rule.getExecutionMode(), rule.getConditionsJson(), rule.getActionsJson()))
                .toList();
        List<String> grantUsers = users.findAll().stream()
                .filter(user -> user.getRole() != UserRole.MASTER)
                .map(User::getUsername)
                .toList();
        List<GrantSnapshot> permissionGrants = grants.findAll().stream()
                .filter(grant -> grant.getUser().getRole() != UserRole.MASTER)
                .map(grant -> new GrantSnapshot(grant.getUser().getUsername(), grant.getTargetType(),
                        grant.getTargetId(), grant.isCanView(), grant.isCanControl()))
                .toList();
        return new ConfigSnapshot(FORMAT_VERSION, Instant.now(), presentations, tree,
                automationRules, grantUsers, permissionGrants);
    }

    @Transactional
    public ImportResult importConfig(ConfigSnapshot snapshot, String actor) {
        validate(snapshot);
        int presentationCount = restorePresentations(snapshot.presentations());
        Map<Long, Long> automationIds = restoreAutomations(snapshot.automations(), actor);
        Map<Long, Long> treeIds = restoreTree(snapshot.tree());
        int grantCount = restoreGrants(snapshot.grantUsers(), snapshot.grants(), treeIds, automationIds);
        return new ImportResult(presentationCount, treeIds.size(), automationIds.size(), grantCount);
    }

    @Scheduled(cron = "${backup.database.cron:0 15 3 * * *}")
    public void scheduledDatabaseBackup() {
        if (scheduledBackupEnabled) createDatabaseBackup();
    }

    public BackupInfo createDatabaseBackup() {
        try {
            Files.createDirectories(backupDirectory);
            Path target = backupDirectory.resolve("smarthome-" + BACKUP_TIME.format(Instant.now()) + ".zip");
            try (Connection connection = dataSource.getConnection()) {
                String url = connection.getMetaData().getURL();
                if (url == null || !url.startsWith("jdbc:h2:file:")) {
                    throw new IllegalStateException("数据库文件备份仅支持 H2 file 模式");
                }
                String escapedPath = target.toString().replace('\\', '/').replace("'", "''");
                try (Statement statement = connection.createStatement()) {
                    statement.execute("BACKUP TO '" + escapedPath + "'");
                }
            }
            cleanupOldBackups();
            return info(target);
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("创建数据库备份失败: " + ex.getMessage(), ex);
        }
    }

    public List<BackupInfo> listDatabaseBackups() {
        try {
            if (!Files.exists(backupDirectory)) return List.of();
            try (Stream<Path> files = Files.list(backupDirectory)) {
                return files.filter(path -> path.getFileName().toString().startsWith("smarthome-"))
                        .filter(path -> path.getFileName().toString().endsWith(".zip"))
                        .sorted(Comparator.comparing(this::lastModified).reversed())
                        .map(this::info)
                        .toList();
            }
        } catch (Exception ex) {
            throw new IllegalStateException("读取数据库备份失败: " + ex.getMessage(), ex);
        }
    }

    private int restorePresentations(List<PresentationSnapshot> snapshots) {
        int updated = 0;
        for (PresentationSnapshot item : snapshots) {
            Optional<HaEntity> found = entities.findById(item.entityId());
            if (found.isEmpty()) continue;
            HaEntity entity = found.get();
            if (item.visible() != null) entity.setVisible(item.visible());
            if (item.favorite() != null) entity.setFavorite(item.favorite());
            entity.setDisplayName(blankToNull(item.displayName()));
            entity.setWidgetType(blankToNull(item.widgetType()));
            if (item.sortOrder() != null) entity.setSortOrder(item.sortOrder());
            if (item.confirmationRequired() != null) entity.setConfirmationRequired(item.confirmationRequired());
            entities.save(entity);
            updated++;
        }
        return updated;
    }

    private Map<Long, Long> restoreAutomations(List<RuleSnapshot> snapshots, String actor) {
        rules.deleteAllInBatch();
        Map<Long, Long> idMap = new HashMap<>();
        for (RuleSnapshot item : snapshots) {
            AutomationRule input = new AutomationRule();
            input.setName(item.name());
            input.setDescription(item.description());
            input.setEnabled(Boolean.TRUE.equals(item.enabled()));
            input.setTriggerType(item.triggerType());
            input.setTriggerConfigJson(item.triggerConfigJson());
            input.setExecutionMode(item.executionMode());
            input.setConditionsJson(item.conditionsJson());
            input.setActionsJson(item.actionsJson());
            AutomationRule saved = automations.save(null, input, actor);
            idMap.put(item.sourceId(), saved.getId());
        }
        return idMap;
    }

    private Map<Long, Long> restoreTree(List<TreeSnapshot> snapshots) {
        nodes.deleteAllInBatch();
        Map<Long, Long> idMap = new HashMap<>();
        List<TreeSnapshot> pending = new ArrayList<>(snapshots);
        while (!pending.isEmpty()) {
            int before = pending.size();
            Iterator<TreeSnapshot> iterator = pending.iterator();
            while (iterator.hasNext()) {
                TreeSnapshot item = iterator.next();
                if (item.parentSourceId() != null && !idMap.containsKey(item.parentSourceId())) continue;
                TreeNode node = new TreeNode();
                node.setParentId(item.parentSourceId() == null ? null : idMap.get(item.parentSourceId()));
                node.setName(item.name());
                node.setNodeType(item.nodeType());
                node.setIcon(blankToNull(item.icon()));
                node.setDeviceId(blankToNull(item.deviceId()));
                node.setEntityId(blankToNull(item.entityId()));
                node.setSortOrder(item.sortOrder());
                TreeNode saved = nodes.save(node);
                idMap.put(item.sourceId(), saved.getId());
                iterator.remove();
            }
            if (pending.size() == before) throw new IllegalArgumentException("配置中的设备树父级无效或存在循环");
        }
        return idMap;
    }

    private int restoreGrants(List<String> grantUsers, List<GrantSnapshot> snapshots,
                              Map<Long, Long> treeIds, Map<Long, Long> automationIds) {
        for (String username : grantUsers) {
            users.findByUsernameIgnoreCase(username)
                    .filter(user -> user.getRole() != UserRole.MASTER)
                    .ifPresent(grants::deleteByUser);
        }
        int restored = 0;
        for (GrantSnapshot item : snapshots) {
            Optional<User> found = users.findByUsernameIgnoreCase(item.username());
            if (found.isEmpty() || found.get().getRole() == UserRole.MASTER) continue;
            String targetId = remapTarget(item.targetType(), item.targetId(), treeIds, automationIds);
            if (targetId == null) continue;
            PermissionGrant grant = new PermissionGrant();
            grant.setUser(found.get());
            grant.setTargetType(item.targetType());
            grant.setTargetId(targetId);
            grant.setCanView(item.canView() || item.canControl());
            grant.setCanControl(item.canControl());
            grants.save(grant);
            restored++;
        }
        return restored;
    }

    private String remapTarget(PermissionTarget type, String targetId,
                               Map<Long, Long> treeIds, Map<Long, Long> automationIds) {
        try {
            if (type == PermissionTarget.NODE) {
                Long mapped = treeIds.get(Long.valueOf(targetId));
                return mapped == null ? null : mapped.toString();
            }
            if (type == PermissionTarget.ACTION && targetId.startsWith("automation:")) {
                Long mapped = automationIds.get(Long.valueOf(targetId.substring("automation:".length())));
                return mapped == null ? null : "automation:" + mapped;
            }
            return targetId;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private void validate(ConfigSnapshot snapshot) {
        if (snapshot == null || snapshot.version() != FORMAT_VERSION) {
            throw new IllegalArgumentException("不支持的配置快照版本");
        }
        requireList(snapshot.presentations(), "实体展示", 20_000);
        requireList(snapshot.tree(), "设备树", 20_000);
        requireList(snapshot.automations(), "自动化", 5_000);
        requireList(snapshot.grantUsers(), "授权账号", 1_000);
        requireList(snapshot.grants(), "权限", 100_000);
        if (snapshot.tree().stream().anyMatch(item -> item.sourceId() == null || item.name() == null
                || item.name().isBlank() || item.nodeType() == null)) {
            throw new IllegalArgumentException("设备树配置不完整");
        }
        if (snapshot.automations().stream().anyMatch(item -> item.sourceId() == null)) {
            throw new IllegalArgumentException("自动化配置缺少来源 ID");
        }
    }

    private void requireList(List<?> list, String label, int maximum) {
        if (list == null) throw new IllegalArgumentException(label + "配置缺失");
        if (list.size() > maximum) throw new IllegalArgumentException(label + "配置数量超过限制");
    }

    private void cleanupOldBackups() throws Exception {
        List<Path> backups;
        try (Stream<Path> files = Files.list(backupDirectory)) {
            backups = files.filter(path -> path.getFileName().toString().startsWith("smarthome-"))
                    .filter(path -> path.getFileName().toString().endsWith(".zip"))
                    .sorted(Comparator.comparing(this::lastModified).reversed())
                    .toList();
        }
        for (int i = retention; i < backups.size(); i++) Files.deleteIfExists(backups.get(i));
    }

    private BackupInfo info(Path path) {
        try {
            return new BackupInfo(path.getFileName().toString(), Files.size(path),
                    Files.getLastModifiedTime(path).toInstant());
        } catch (Exception ex) {
            throw new IllegalStateException("读取备份文件信息失败", ex);
        }
    }

    private Instant lastModified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toInstant();
        } catch (Exception ex) {
            return Instant.EPOCH;
        }
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    public record ConfigSnapshot(int version, Instant exportedAt,
                                 List<PresentationSnapshot> presentations,
                                 List<TreeSnapshot> tree,
                                 List<RuleSnapshot> automations,
                                 List<String> grantUsers,
                                 List<GrantSnapshot> grants) {}

    public record PresentationSnapshot(String entityId, Boolean visible, Boolean favorite,
                                       String displayName, String widgetType, Integer sortOrder,
                                       Boolean confirmationRequired) {}

    public record TreeSnapshot(Long sourceId, Long parentSourceId, String name, TreeNodeType nodeType,
                               String icon, String deviceId, String entityId, int sortOrder) {}

    public record RuleSnapshot(Long sourceId, String name, String description, Boolean enabled,
                               AutomationTriggerType triggerType, String triggerConfigJson,
                               AutomationExecutionMode executionMode, String conditionsJson,
                               String actionsJson) {}

    public record GrantSnapshot(String username, PermissionTarget targetType, String targetId,
                                boolean canView, boolean canControl) {}

    public record ImportResult(int presentations, int treeNodes, int automations, int grants) {}
    public record BackupInfo(String filename, long bytes, Instant createdAt) {}
}
