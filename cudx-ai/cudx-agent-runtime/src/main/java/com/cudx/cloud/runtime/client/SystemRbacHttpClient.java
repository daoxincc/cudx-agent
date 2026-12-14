package com.cudx.cloud.runtime.client;

import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

import java.util.List;

/**
 * 系统管理 RBAC 服务（{@code cudx-system-service}）声明式 HTTP 接口客户端。
 */
@HttpExchange("http://cudx-system-service/api/v1/roles")
public interface SystemRbacHttpClient {

    /**
     * 根据角色编码列表查询允许访问的技能名称集合。
     *
     * @param roles 逗号分隔的角色编码字符串
     * @return 包含允许访问技能列表的统一响应对象
     */
    @GetExchange("/allowed-skills")
    R<AllowedSkillsPayload> resolveAllowedSkills(@RequestParam("roles") String roles);

    /**
     * 角色可访问技能权限响应载荷。
     *
     * @param roles      解析后的角色编码列表
     * @param isAdmin    是否为管理员角色（拥有全部技能权限）
     * @param skillNames 允许访问的技能名称列表
     */
    record AllowedSkillsPayload(
            List<String> roles,
            boolean isAdmin,
            List<String> skillNames
    ) {}
}
