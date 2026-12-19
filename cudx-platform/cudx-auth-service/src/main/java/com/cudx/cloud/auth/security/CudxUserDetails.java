package com.cudx.cloud.auth.security;

import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.security.DataScopeType;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.io.Serial;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * CUDX OAuth2 认证主体对象，封装用户身份、租户、激活组织、数据权限范围、角色与功能权限快照。
 */
public class CudxUserDetails implements UserDetails {

    @Serial
    private static final long serialVersionUID = 2L;

    private final String userId;
    private final String tenantId;
    private final String username;
    private final String nickname;
    private final String passwordHash;
    private final boolean enabled;
    private final boolean admin;
    private final String activeOrgId;
    private final String activeOrgCode;
    private final String activeOrgName;
    private final String dataScope;
    private final List<String> allowedOrgIds;
    private final List<String> roles;
    private final List<String> permissions;

    /**
     * 构造认证主体参数载体。
     */
    public record InitSpec(
            String userId,
            String tenantId,
            String username,
            String nickname,
            String passwordHash,
            boolean enabled,
            boolean admin,
            String activeOrgId,
            String activeOrgCode,
            String activeOrgName,
            String dataScope,
            List<String> allowedOrgIds,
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
        this.tenantId = spec.tenantId() != null ? spec.tenantId() : TenantConstants.DEFAULT_TENANT;
        this.username = spec.username();
        this.nickname = spec.nickname() != null ? spec.nickname() : spec.username();
        this.passwordHash = spec.passwordHash();
        this.enabled = spec.enabled();
        this.admin = spec.admin();
        this.activeOrgId = spec.activeOrgId() != null ? spec.activeOrgId() : "";
        this.activeOrgCode = spec.activeOrgCode() != null ? spec.activeOrgCode() : "";
        this.activeOrgName = spec.activeOrgName() != null ? spec.activeOrgName() : "";
        this.dataScope = spec.dataScope() != null ? spec.dataScope()
                : (spec.admin() ? DataScopeType.ALL.name() : DataScopeType.SELF.name());
        this.allowedOrgIds = spec.allowedOrgIds() != null ? List.copyOf(spec.allowedOrgIds()) : List.of();
        this.roles = spec.roles() != null ? List.copyOf(spec.roles()) : List.of();
        this.permissions = spec.permissions() != null ? List.copyOf(spec.permissions()) : List.of();
    }

    public String getUserId() {
        return userId;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getNickname() {
        return nickname;
    }

    public boolean isAdmin() {
        return admin;
    }

    public String getActiveOrgId() {
        return activeOrgId;
    }

    public String getActiveOrgCode() {
        return activeOrgCode;
    }

    public String getActiveOrgName() {
        return activeOrgName;
    }

    public String getDataScope() {
        return dataScope;
    }

    public List<String> getAllowedOrgIds() {
        return allowedOrgIds;
    }

    public List<String> getRoles() {
        return roles;
    }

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
