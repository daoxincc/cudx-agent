package com.cudx.cloud.auth.client;

import com.cudx.cloud.auth.dto.SystemUserAuthDTO;
import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

import java.util.Map;

/**
 * 调用 {@code cudx-system-service} 内部认证接口的声明式客户端。
 */
@HttpExchange("http://cudx-system-service/api/v1/system/internal/auth")
public interface SystemAuthClient {

    /**
     * 按用户名查询用户认证凭据与权限快照。
     *
     * @param username 登录用户名
     * @return 包装后的用户认证信息
     */
    @GetExchange("/user/{username}")
    R<SystemUserAuthDTO> loadUserByUsername(@PathVariable("username") String username);

    /**
     * 按用户 ID 查询完整用户画像。
     *
     * @param userId 用户主键 ID
     * @return 包装后的用户画像映射
     */
    @GetExchange("/profile/{userId}")
    R<Map<String, Object>> getUserProfile(@PathVariable("userId") String userId);
}
