package com.cudx.cloud.api.job.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

/**
 * 定时任务执行器配置属性（{@code cudx.job.executor.*}）。
 */
@ConfigurationProperties(prefix = "cudx.job.executor")
public class CudxJobExecutorProperties {

    /**
     * 是否启用执行器自动注册与内部端点（默认开启）。
     */
    private boolean enabled = true;

    /**
     * 调度中心与执行器之间的内部共享鉴权令牌（{@code X-Job-Token}）。
     */
    private String accessToken = "cudx-job-internal-token-2026";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getAccessToken() {
        return accessToken;
    }

    public void setAccessToken(String accessToken) {
        this.accessToken = accessToken;
    }

    /**
     * 统一校验调度和回调请求的共享令牌，配置缺失时拒绝访问。
     *
     * @param incomingToken 请求令牌
     * @return 已配置非空令牌且请求令牌完全匹配时返回真
     */
    public boolean acceptsToken(String incomingToken) {
        return StringUtils.hasText(accessToken) && accessToken.equals(incomingToken);
    }
}
