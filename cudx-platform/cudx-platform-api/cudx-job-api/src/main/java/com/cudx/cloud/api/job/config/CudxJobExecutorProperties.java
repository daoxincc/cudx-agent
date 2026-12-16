package com.cudx.cloud.api.job.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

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
}
