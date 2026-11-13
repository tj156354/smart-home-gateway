package com.smarthome.service;

import com.smarthome.model.*;
import com.smarthome.repository.PermissionGrantRepository;
import com.smarthome.repository.UserRepository;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class PermissionService {
    private final UserRepository users;
    private final PermissionGrantRepository grants;

    public PermissionService(UserRepository users, PermissionGrantRepository grants) {
        this.users = users;
        this.grants = grants;
    }

    public User requireUser(String username) {
        return users.findByUsernameIgnoreCase(username).filter(User::isEnabled)
                .orElseThrow(() -> new AccessDeniedException("账号不可用"));
    }

    public boolean isElevated(String username) {
        UserRole role = requireUser(username).getRole();
        return role == UserRole.MASTER || role == UserRole.ADMIN;
    }

    public boolean canView(String username, PermissionTarget type, String targetId) {
        User user = requireUser(username);
        if (user.getRole() == UserRole.MASTER || user.getRole() == UserRole.ADMIN) return true;
        return grants.findByUserAndTargetTypeAndTargetId(user, type, targetId)
                .map(PermissionGrant::isCanView).orElse(false);
    }

    public boolean canControl(String username, PermissionTarget type, String targetId) {
        User user = requireUser(username);
        if (user.getRole() == UserRole.MASTER || user.getRole() == UserRole.ADMIN) return true;
        return grants.findByUserAndTargetTypeAndTargetId(user, type, targetId)
                .map(PermissionGrant::isCanControl).orElse(false);
    }

    public void requireView(String username, PermissionTarget type, String targetId) {
        if (!canView(username, type, targetId)) throw new AccessDeniedException("无权查看该功能");
    }

    public void requireControl(String username, PermissionTarget type, String targetId) {
        if (!canControl(username, type, targetId)) throw new AccessDeniedException("无权控制该功能");
    }

    public List<PermissionGrant> grantsFor(String username) {
        return grants.findByUser(requireUser(username));
    }
}
