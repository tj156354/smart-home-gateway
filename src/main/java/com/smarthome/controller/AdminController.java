package com.smarthome.controller;

import com.smarthome.dto.UserView;
import com.smarthome.model.*;
import com.smarthome.repository.HaDeviceRepository;
import com.smarthome.repository.HaEntityRepository;
import com.smarthome.service.AuditService;
import com.smarthome.service.AlbumIndexService;
import com.smarthome.service.HaSyncService;
import com.smarthome.service.HostMonitorService;
import com.smarthome.service.PermissionService;
import com.smarthome.service.UserAdminService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('MASTER')")
public class AdminController {
    private final UserAdminService userAdmin;
    private final PermissionService permissions;
    private final HaEntityRepository entities;
    private final HaDeviceRepository devices;
    private final AuditService audit;
    private final HaSyncService sync;
    private final HostMonitorService monitor;
    private final AlbumIndexService album;

    public AdminController(UserAdminService userAdmin, PermissionService permissions,
                           HaEntityRepository entities, HaDeviceRepository devices, AuditService audit,
                           HaSyncService sync, HostMonitorService monitor, AlbumIndexService album) {
        this.userAdmin = userAdmin;
        this.permissions = permissions;
        this.entities = entities;
        this.devices = devices;
        this.audit = audit;
        this.sync = sync;
        this.monitor = monitor;
        this.album = album;
    }

    @GetMapping("/host-status")
    public HostMonitorService.HostView hostStatus() {
        return monitor.snapshot();
    }

    /** 相册索引状态（库内照片数/地点数/相似组数/缩略图占用/上次索引时间）。 */
    @GetMapping("/album/status")
    public AlbumIndexService.AlbumStatus albumStatus() {
        return album.status();
    }

    /** 手动触发相册全量重建索引（异步，夜间 cron 之外的即时补建）。 */
    @PostMapping("/album/reindex")
    public Map<String, String> albumReindex(Authentication actor) {
        album.triggerReindex();
        audit.record(actor.getName(), "ALBUM_REINDEX", null, null, true);
        return Map.of("status", "scheduled");
    }

    @GetMapping("/users")
    public List<UserView> users() { return userAdmin.list(); }

    @PostMapping("/users")
    public UserView createUser(@RequestBody CreateUser request, Authentication actor) {
        UserView user = userAdmin.create(request.username(), request.password(), request.displayName(), request.role());
        audit.record(actor.getName(), "USER_CREATE", user.username(), user.role().name(), true);
        return user;
    }

    @PatchMapping("/users/{id}")
    public UserView updateUser(@PathVariable Long id, @RequestBody UpdateUser request, Authentication actor) {
        UserView user = userAdmin.update(id, request.displayName(), request.role(), request.enabled());
        audit.record(actor.getName(), "USER_UPDATE", user.username(), null, true);
        return user;
    }

    @DeleteMapping("/users/{id}")
    public Map<String, String> deleteUser(@PathVariable Long id, Authentication actor) {
        String username = userAdmin.list().stream().filter(item -> item.id().equals(id))
                .findFirst().map(UserView::username).orElse(String.valueOf(id));
        userAdmin.delete(id);
        audit.record(actor.getName(), "USER_DELETE", username, null, true);
        return Map.of("status", "deleted");
    }

    @PostMapping("/users/{id}/password")
    public void resetPassword(@PathVariable Long id, @RequestBody PasswordRequest request, Authentication actor) {
        userAdmin.resetPassword(id, request.password());
        audit.record(actor.getName(), "PASSWORD_RESET", String.valueOf(id), null, true);
    }

    @GetMapping("/users/{id}/permissions")
    public List<GrantView> getPermissions(@PathVariable Long id) {
        UserView user = userAdmin.list().stream().filter(item -> item.id().equals(id)).findFirst().orElseThrow();
        return permissions.grantsFor(user.username()).stream().map(GrantView::from).toList();
    }

    @PutMapping("/users/{id}/permissions")
    public List<GrantView> setPermissions(@PathVariable Long id,
                                          @RequestBody List<UserAdminService.GrantInput> inputs,
                                          Authentication actor) {
        List<GrantView> result = userAdmin.replacePermissions(id, inputs).stream().map(GrantView::from).toList();
        audit.record(actor.getName(), "PERMISSIONS_UPDATE", String.valueOf(id), "count=" + result.size(), true);
        return result;
    }

    @PatchMapping("/entities/{entityId}/presentation")
    public HaEntity presentation(@PathVariable String entityId, @RequestBody PresentationRequest request,
                                 Authentication actor) {
        HaEntity entity = entities.findById(entityId).orElseThrow();
        if (request.visible() != null) entity.setVisible(request.visible());
        if (request.favorite() != null) entity.setFavorite(request.favorite());
        if (request.displayName() != null) entity.setDisplayName(request.displayName().isBlank() ? null : request.displayName());
        if (request.widgetType() != null) entity.setWidgetType(request.widgetType().isBlank() ? null : request.widgetType());
        if (request.sortOrder() != null) entity.setSortOrder(request.sortOrder());
        if (request.confirmationRequired() != null) entity.setConfirmationRequired(request.confirmationRequired());
        audit.record(actor.getName(), "PRESENTATION_UPDATE", entityId, null, true);
        return entities.save(entity);
    }

    @PostMapping("/entities/hide-secondary")
    public Map<String, Integer> hideSecondary(Authentication actor) {
        int hidden = sync.hideSecondaryEntities();
        audit.record(actor.getName(), "ENTITY_BULK_HIDE", String.valueOf(hidden), null, true);
        return Map.of("hidden", hidden);
    }

    @PostMapping("/entities/bulk-presentation")
    public Map<String, Integer> bulkPresentation(@RequestBody BulkPresentationRequest request, Authentication actor) {
        int updated = 0;
        for (String entityId : request.entityIds() == null ? List.<String>of() : request.entityIds()) {
            HaEntity entity = entities.findById(entityId).orElse(null);
            if (entity == null) continue;
            if (request.visible() != null) entity.setVisible(request.visible());
            if (request.favorite() != null) entity.setFavorite(request.favorite());
            entities.save(entity);
            updated++;
        }
        audit.record(actor.getName(), "PRESENTATION_BULK", String.valueOf(updated), "visible=" + request.visible(), true);
        return Map.of("updated", updated);
    }

    @PostMapping("/devices/{deviceId}/organized")
    public HaDevice organized(@PathVariable String deviceId) {
        HaDevice device = devices.findById(deviceId).orElseThrow();
        device.setPending(false);
        return devices.save(device);
    }

    @GetMapping("/audit")
    public List<AuditLog> audit(@RequestParam(defaultValue = "50") int limit) {
        return audit.recent(limit);
    }

    public record CreateUser(String username, String password, String displayName, UserRole role) {}
    public record UpdateUser(String displayName, UserRole role, Boolean enabled) {}
    public record PasswordRequest(String password) {}
    public record PresentationRequest(Boolean visible, Boolean favorite, String displayName,
                                      String widgetType, Integer sortOrder, Boolean confirmationRequired) {}
    public record BulkPresentationRequest(List<String> entityIds, Boolean visible, Boolean favorite) {}
    public record GrantView(Long id, PermissionTarget targetType, String targetId,
                            boolean canView, boolean canControl) {
        static GrantView from(PermissionGrant grant) {
            return new GrantView(grant.getId(), grant.getTargetType(), grant.getTargetId(),
                    grant.isCanView(), grant.isCanControl());
        }
    }
}
