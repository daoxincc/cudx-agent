package com.cudx.cloud.api.system.client;

import com.cudx.cloud.api.system.dto.AllowedSkillsPayload;
import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

/**
 * 系统管理 RBAC 服务（{@code cudx-system-service}）内部声明式 HTTP 接口客户端。
 * <p>
 * 路径归属于 {@code /api/v1/system/internal/**}，已在网关层禁止外部直接访问。
 */
@HttpExchange("http://cudx-system-service/api/v1/system/internal/auth/roles")
public interface SystemRbacClient {

    /**
     * 根据角色编码列表查询允许访问的技能名称集合。
     *
     * @param roles 逗号分隔的角色编码字符串
     * @return 包含允许访问技能列表的统一响应对象
     */
    @GetExchange("/allowed-skills")
    R<AllowedSkillsPayload> resolveAllowedSkills(@RequestParam("roles") String roles);
}
