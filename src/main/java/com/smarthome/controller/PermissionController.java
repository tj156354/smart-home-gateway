package com.smarthome.controller;

import com.smarthome.model.PermissionGrant;
import com.smarthome.model.PermissionTarget;
import com.smarthome.service.PermissionService;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/permissions")
public class PermissionController {
    private final PermissionService permissions;

    public PermissionController(PermissionService permissions) {
        this.permissions = permissions;
    }

    @GetMapping("/mine")
    public Map<String, Object> mine(Authentication authentication) {
        String username = authentication.getName();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("elevated", permissions.isElevated(username));
        result.put("pages", permissions.grantsFor(username).stream()
                .filter(grant -> grant.getTargetType() == PermissionTarget.PAGE)
                .collect(java.util.stream.Collectors.toMap(PermissionGrant::getTargetId,
                        PermissionGrant::isCanView, (a, b) -> b)));
        return result;
    }
}
