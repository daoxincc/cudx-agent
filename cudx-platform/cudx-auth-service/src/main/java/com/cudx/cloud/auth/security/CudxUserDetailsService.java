package com.cudx.cloud.auth.security;

import com.cudx.cloud.api.system.client.SystemAuthClient;
import com.cudx.cloud.api.system.dto.SystemUserAuthDTO;
import com.cudx.cloud.auth.enums.AuthErrorCode;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.exception.BusinessException;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;

import java.util.List;
import java.util.UUID;

/**
 * 基于 {@code cudx-system-service} 内部接口的 Spring Security 用户与激活组织上下文加载服务。
 */
@Service
public class CudxUserDetailsService implements UserDetailsService {

    private final SystemAuthClient systemAuthClient;

    /**
     * 构造方法，注入系统内部认证客户端。
     *
     * @param systemAuthClient 系统内部认证客户端
     */
    public CudxUserDetailsService(SystemAuthClient systemAuthClient) {
        this.systemAuthClient = systemAuthClient;
    }

    /**
     * 根据用户名加载用户认证凭据与默认主组织权限快照。
     *
     * @param username 登录用户名
     * @return {@link CudxUserDetails} 认证主体
     * @throws UsernameNotFoundException 用户不存在时抛出
     */
    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        if (username == null || username.isBlank()) {
            throw new UsernameNotFoundException("用户名不能为空");
        }
        try {
            R<SystemUserAuthDTO> response = systemAuthClient.loadUserByUsername(username.trim());
            SystemUserAuthDTO dto = response != null ? response.data() : null;
            if (dto == null || dto.id() == null) {
                throw new UsernameNotFoundException("用户不存在: " + username);
            }
            return toUserDetails(dto);
        } catch (HttpClientErrorException.NotFound ex) {
            throw new UsernameNotFoundException("用户不存在: " + username, ex);
        } catch (HttpClientErrorException.Forbidden ex) {
            // 当前账号未分配有效组织任职或已被禁用
            throw BusinessException.of(AuthErrorCode.NO_ACTIVE_ORG_ASSIGNMENT);
        }
    }

    /**
     * 按用户 ID 与指定目标激活组织校验任职并加载该组织的权限与数据范围快照。
     *
     * @param userId      用户主键 ID
     * @param targetOrgId 目标激活组织 ID（为空时优先恢复上次激活组织，其次回退首个有效组织）
     * @param strict      是否严格校验目标组织存在有效任职（切换组织时传 {@code true} 并持久化上次激活组织；续期传 {@code false} 允许降级）
     * @return 目标激活组织下的认证主体
     */
    public CudxUserDetails loadUserByIdAndOrg(UUID userId, UUID targetOrgId, boolean strict) {
        try {
            R<SystemUserAuthDTO> response = systemAuthClient.loadUserByIdAndOrg(userId, targetOrgId, strict);
            SystemUserAuthDTO dto = response != null ? response.data() : null;
            if (dto == null || dto.id() == null) {
                // 用户不存在或已删除
                throw BusinessException.of(AuthErrorCode.USER_NOT_FOUND_OR_DELETED);
            }
            return toUserDetails(dto);
        } catch (HttpClientErrorException.Forbidden ex) {
            // 无权切换至未任职或已停用的组织
            throw BusinessException.of(AuthErrorCode.ORG_SWITCH_FORBIDDEN);
        } catch (HttpClientErrorException.NotFound ex) {
            // 用户不存在或已删除
            throw BusinessException.of(AuthErrorCode.USER_NOT_FOUND_OR_DELETED);
        }
    }

    /**
     * 将系统服务返回的用户认证传输对象转换为 Spring Security {@link CudxUserDetails} 主体。
     *
     * @param dto 系统用户认证信息传输对象
     * @return 用户认证详情对象
     */
    private CudxUserDetails toUserDetails(SystemUserAuthDTO dto) {
        List<String> allowedOrgs = dto.allowedOrgIds() != null
                ? dto.allowedOrgIds().stream().map(UUID::toString).toList()
                : List.of();
        return new CudxUserDetails(new CudxUserDetails.InitSpec(
                dto.id().toString(),
                dto.tenantId(),
                dto.username(),
                dto.nickname(),
                dto.passwordHash(),
                EnableStatus.isActive(dto.status()),
                dto.isAdmin(),
                dto.activeOrgId() != null ? dto.activeOrgId().toString() : "",
                dto.activeOrgCode(),
                dto.activeOrgName(),
                dto.dataScope(),
                allowedOrgs,
                dto.roles(),
                dto.permissions()
        ));
    }
}
