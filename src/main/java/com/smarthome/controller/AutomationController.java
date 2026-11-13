package com.smarthome.controller;

import com.smarthome.model.AutomationExecution;
import com.smarthome.model.AutomationRule;
import com.smarthome.model.PermissionTarget;
import com.smarthome.service.AuditService;
import com.smarthome.service.AutomationService;
import com.smarthome.service.PermissionService;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/automations")
public class AutomationController {
    private final AutomationService automations;
    private final PermissionService permissions;
    private final AuditService audit;

    public AutomationController(AutomationService automations, PermissionService permissions, AuditService audit) {
        this.automations = automations;
        this.permissions = permissions;
        this.audit = audit;
    }

    @GetMapping
    public List<AutomationRule> list(Authentication authentication) {
        requirePage(authentication.getName());
        return automations.list();
    }

    @GetMapping("/{id}")
    public AutomationRule get(@PathVariable Long id, Authentication authentication) {
        requirePage(authentication.getName());
        return automations.get(id);
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('MASTER','ADMIN')")
    public AutomationRule create(@RequestBody AutomationRule input, Authentication authentication) {
        AutomationRule result = automations.save(null, input, authentication.getName());
        audit.record(authentication.getName(), "AUTOMATION_CREATE", String.valueOf(result.getId()), result.getName(), true);
        return result;
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('MASTER','ADMIN')")
    public AutomationRule update(@PathVariable Long id, @RequestBody AutomationRule input,
                                 Authentication authentication) {
        AutomationRule result = automations.save(id, input, authentication.getName());
        audit.record(authentication.getName(), "AUTOMATION_UPDATE", String.valueOf(id), result.getName(), true);
        return result;
    }

    @PostMapping("/{id}/duplicate")
    @PreAuthorize("hasAnyRole('MASTER','ADMIN')")
    public AutomationRule duplicate(@PathVariable Long id, Authentication authentication) {
        return automations.duplicate(id, authentication.getName());
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('MASTER','ADMIN')")
    public void delete(@PathVariable Long id, Authentication authentication) {
        automations.delete(id);
        audit.record(authentication.getName(), "AUTOMATION_DELETE", String.valueOf(id), null, true);
    }

    @PostMapping("/{id}/run")
    public AutomationExecution run(@PathVariable Long id, Authentication authentication) {
        String username = authentication.getName();
        permissions.requireControl(username, PermissionTarget.ACTION, "automation:" + id);
        AutomationExecution execution = automations.run(id, username);
        audit.record(username, "AUTOMATION_RUN", String.valueOf(id), execution.getStatus(),
                "SUCCESS".equals(execution.getStatus()));
        return execution;
    }

    @GetMapping("/executions/recent")
    public List<AutomationExecution> executions(@RequestParam(required = false) Long ruleId,
                                                @RequestParam(defaultValue = "50") int limit,
                                                Authentication authentication) {
        requirePage(authentication.getName());
        return automations.executions(ruleId, limit);
    }

    private void requirePage(String username) {
        if (!permissions.canView(username, PermissionTarget.PAGE, "automation")) {
            throw new AccessDeniedException("无权查看自动化页面");
        }
    }
}
