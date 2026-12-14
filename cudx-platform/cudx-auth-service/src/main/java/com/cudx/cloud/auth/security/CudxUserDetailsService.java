package com.cudx.cloud.auth.security;

import com.cudx.cloud.auth.client.SystemAuthClient;
import com.cudx.cloud.auth.dto.SystemUserAuthDTO;
import com.cudx.cloud.common.api.R;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;

/**
 * 基于 {@code cudx-system-service} 内部接口的 Spring Security 用户加载服务。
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
     * 根据用户名加载用户认证凭据与权限快照。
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
            return new CudxUserDetails(new CudxUserDetails.InitSpec(
                    dto.id().toString(),
                    dto.tenantId(),
                    dto.username(),
                    dto.nickname(),
                    dto.passwordHash(),
                    "ACTIVE".equalsIgnoreCase(dto.status()),
                    dto.isAdmin(),
                    dto.roles(),
                    dto.permissions()
            ));
        } catch (HttpClientErrorException.NotFound ex) {
            throw new UsernameNotFoundException("用户不存在: " + username, ex);
        }
    }
}
