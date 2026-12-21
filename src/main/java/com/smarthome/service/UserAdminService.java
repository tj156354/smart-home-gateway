package com.smarthome.service;

import com.smarthome.dto.UserView;
import com.smarthome.model.*;
import com.smarthome.repository.PermissionGrantRepository;
import com.smarthome.repository.RefreshTokenRepository;
import com.smarthome.repository.UserRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class UserAdminService {
    private final UserRepository users;
    private final PermissionGrantRepository grants;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordEncoder passwordEncoder;
    private final FileBrowserService files;

    public UserAdminService(UserRepository users, PermissionGrantRepository grants,
                            RefreshTokenRepository refreshTokens, PasswordEncoder passwordEncoder,
                            FileBrowserService files) {
        this.users = users;
        this.grants = grants;
        this.refreshTokens = refreshTokens;
        this.passwordEncoder = passwordEncoder;
        this.files = files;
    }

    public List<UserView> list() {
        return users.findAll().stream().map(UserView::from).toList();
    }

    public UserView create(String username, String password, String displayName, UserRole role) {
        validate(username, password);
        if (users.existsByUsernameIgnoreCase(username)) throw new IllegalArgumentException("用户名已存在");
        if (role == UserRole.MASTER) throw new IllegalArgumentException("不能创建第二个主账号");
        User user = new User();
        user.setUsername(username.trim());
        user.setDisplayName(displayName == null || displayName.isBlank() ? username.trim() : displayName.trim());
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setRole(role == null ? UserRole.MEMBER : role);
        UserView created = UserView.from(users.save(user));
        files.createPrivateFolders(created.username());
        return created;
    }

    @Transactional
    public UserView update(Long id, String displayName, UserRole role, Boolean enabled) {
        User user = users.findById(id).orElseThrow();
        if (user.getRole() == UserRole.MASTER && (role != null && role != UserRole.MASTER || Boolean.FALSE.equals(enabled))) {
            throw new IllegalArgumentException("主账号不可降级或停用");
        }
        if (displayName != null && !displayName.isBlank()) user.setDisplayName(displayName.trim());
        if (role != null && role != UserRole.MASTER) user.setRole(role);
        if (enabled != null) user.setEnabled(enabled);
        if (Boolean.FALSE.equals(enabled)) revokeAll(user);
        return UserView.from(users.save(user));
    }

    /** 删除账号：连带撤销并清除其刷新令牌与权限授权。私有文件夹与其中的文件一律保留（不动家庭文件）。 */
    @Transactional
    public void delete(Long id) {
        User user = users.findById(id).orElseThrow();
        if (user.getRole() == UserRole.MASTER) throw new IllegalArgumentException("主账号不可删除");
        refreshTokens.deleteByUser(user);
        grants.deleteByUser(user);
        users.delete(user);
    }

    @Transactional
    public void resetPassword(Long id, String password) {
        if (password == null || password.length() < 8 || password.length() > 72) {
            throw new IllegalArgumentException("密码长度需为 8-72 位");
        }
        User user = users.findById(id).orElseThrow();
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setPasswordChangedAt(LocalDateTime.now());
        users.save(user);
        revokeAll(user);
    }

    @Transactional
    public List<PermissionGrant> replacePermissions(Long userId, List<GrantInput> inputs) {
        User user = users.findById(userId).orElseThrow();
        if (user.getRole() == UserRole.MASTER) throw new IllegalArgumentException("主账号无需配置权限");
        grants.deleteByUser(user);
        return inputs.stream().map(input -> {
            PermissionGrant grant = new PermissionGrant();
            grant.setUser(user);
            grant.setTargetType(input.targetType());
            grant.setTargetId(input.targetId());
            grant.setCanView(input.canView() || input.canControl());
            grant.setCanControl(input.canControl());
            return grants.save(grant);
        }).toList();
    }

    private void revokeAll(User user) {
        refreshTokens.findByUserAndRevokedFalse(user).forEach(token -> token.setRevoked(true));
    }

    private void validate(String username, String password) {
        if (username == null || !username.trim().matches("[A-Za-z0-9_\\-]{3,32}"))
            throw new IllegalArgumentException("用户名格式不正确");
        if (password == null || password.length() < 8 || password.length() > 72)
            throw new IllegalArgumentException("密码长度需为 8-72 位");
    }

    public record GrantInput(PermissionTarget targetType, String targetId, boolean canView, boolean canControl) {}
}
