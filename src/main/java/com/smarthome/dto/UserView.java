package com.smarthome.dto;

import com.smarthome.model.User;
import com.smarthome.model.UserRole;

public record UserView(Long id, String username, String displayName, UserRole role, boolean enabled) {
    public static UserView from(User user) {
        return new UserView(user.getId(), user.getUsername(), user.getDisplayName(), user.getRole(), user.isEnabled());
    }
}
