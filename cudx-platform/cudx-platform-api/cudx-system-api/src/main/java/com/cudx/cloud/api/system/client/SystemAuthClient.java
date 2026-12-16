package com.cudx.cloud.api.system.client;

import com.cudx.cloud.api.system.dto.SystemUserAuthDTO;
import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 调用 {@code cudx-system-service} 内部认证接口的声明式客户端。
 */
@HttpExchange("http://cudx-system-service/api/v1/system/internal/auth")
public interface SystemAuthClient {

    /**
     * 按用户名查询用户认证凭据与默认主组织权限快照。
     *
     * @param username 登录用户名
     * @return 包装后的用户认证信息
     */
    @GetExchange("/user/{username}")
    R<SystemUserAuthDTO> loadUserByUsername(@PathVariable("username") String username);

    /**
     * 按用户 ID 与指定目标组织校验任职并加载该激活组织下的认证与权限快照。
     *
     * @param userId 用户主键 ID
     * @param orgId  目标组织 ID（可为空）
     * @param strict 是否严格校验目标组织必须存在有效任职（切换组织时传 {@code true} 并持久化上次激活组织；续期时传 {@code false} 允许降级）
     * @return 目标激活组织下的用户认证信息
     */
    @GetExchange("/user-id/{userId}")
    R<SystemUserAuthDTO> loadUserByIdAndOrg(
            @PathVariable("userId") UUID userId,
            @RequestParam(value = "orgId", required = false) UUID orgId,
            @RequestParam(value = "strict", defaultValue = "false") boolean strict
    );

    /**
     * 按用户 ID 与指定激活组织查询完整用户画像。
     *
     * @param userId 用户主键 ID
     * @param orgId  当前激活组织 ID（可为空）
     * @return 包装后的用户画像映射
     */
    @GetExchange("/profile/{userId}")
    R<Map<String, Object>> getUserProfile(
            @PathVariable("userId") String userId,
            @RequestParam(value = "orgId", required = false) UUID orgId
    );

    /**
     * 查询指定租户下全部启用状态用户的 ID 列表（供通知中心等平台服务全员广播展开使用）。
     *
     * @param tenantId 租户 ID（为空时默认 default）
     * @return 活跃用户 ID 字符串列表
     */
    @GetExchange("/active-user-ids")
    R<List<String>> listActiveUserIds(
            @RequestParam(value = "tenantId", required = false) String tenantId
    );
}
