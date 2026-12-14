package com.cudx.cloud.auth.security;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.io.Serial;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * CUDX OAuth2 认证主体对象，封装用户身份、租户、角色与功能权限快照。
 */
public class CudxUserDetails implements UserDetails {

    @Serial
    private static final long serialVersionUID = 1L;

    private final String userId;
    private final String tenantId;
    private final String username;
    private final String nickname;
    private final String passwordHash;
    private final boolean enabled;
    private final boolean admin;
    private final List<String> roles;
    private final List<String> permissions;

    /**
     * 构造认证主体参数载体。
     *
     * @param userId       用户唯一标识
     * @param tenantId     租户标识
     * @param username     登录用户名
     * @param nickname     用户昵称
     * @param passwordHash 密码哈希
     * @param enabled      账号是否启用
     * @param admin        是否为管理员
     * @param roles        角色编码列表
     * @param permissions  权限码列表
     */
    public record InitSpec(
            String userId,
            String tenantId,
            String username,
            String nickname,
            String passwordHash,
            boolean enabled,
            boolean admin,
            List<String> roles,
            List<String> permissions
    ) {
    }

    /**
     * 基于参数载体构造用户认证主体。
     *
     * @param spec 初始化参数载体
     */
    public CudxUserDetails(InitSpec spec) {
        this.userId = spec.userId();
        this.tenantId = spec.tenantId() != null ? spec.tenantId() : "default";
        this.username = spec.username();
        this.nickname = spec.nickname() != null ? spec.nickname() : spec.username();
        this.passwordHash = spec.passwordHash();
        this.enabled = spec.enabled();
        this.admin = spec.admin();
        this.roles = spec.roles() != null ? List.copyOf(spec.roles()) : List.of();
        this.permissions = spec.permissions() != null ? List.copyOf(spec.permissions()) : List.of();
    }

    /**
     * 获取用户唯一标识。
     *
     * @return 用户 ID 字符串
     */
    public String getUserId() {
        return userId;
    }

    /**
     * 获取所属租户标识。
     *
     * @return 租户标识
     */
    public String getTenantId() {
        return tenantId;
    }

    /**
     * 获取用户昵称。
     *
     * @return 用户昵称
     */
    public String getNickname() {
        return nickname;
    }

    /**
     * 判断当前用户是否为管理员。
     *
     * @return 管理员返回 {@code true}
     */
    public boolean isAdmin() {
        return admin;
    }

    /**
     * 获取角色编码列表。
     *
     * @return 不可变角色编码列表
     */
    public List<String> getRoles() {
        return roles;
    }

    /**
     * 获取功能权限码列表。
     *
     * @return 不可变权限码列表
     */
    public List<String> getPermissions() {
        return permissions;
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        List<GrantedAuthority> authorities = new ArrayList<>();
        for (String role : roles) {
            authorities.add(new SimpleGrantedAuthority("ROLE_" + role));
        }
        for (String perm : permissions) {
            authorities.add(new SimpleGrantedAuthority(perm));
        }
        return authorities;
    }

    @Override
    public String getPassword() {
        return passwordHash;
    }

    @Override
    public String getUsername() {
        return username;
    }

    @Override
    public boolean isEnabled() {
        return enabled;
    }
}
