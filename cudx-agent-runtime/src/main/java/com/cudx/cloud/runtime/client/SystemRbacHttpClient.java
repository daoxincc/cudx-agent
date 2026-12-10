package com.cudx.cloud.runtime.client;

import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

import java.util.List;

/**
 * 系统管理 RBAC 服务（{@code cudx-system-service}）声明式 HTTP 接口客户端。
 */
@HttpExchange("/api/v1/roles")
public interface SystemRbacHttpClient {

    @GetExchange("/allowed-skills")
    R<AllowedSkillsPayload> resolveAllowedSkills(@RequestParam("roles") String roles);

    record AllowedSkillsPayload(
            List<String> roles,
            boolean isAdmin,
            List<String> skillNames
    ) {}
}
