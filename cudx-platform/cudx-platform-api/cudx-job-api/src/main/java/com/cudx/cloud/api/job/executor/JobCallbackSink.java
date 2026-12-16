package com.cudx.cloud.api.job.executor;

import com.cudx.cloud.api.job.dto.JobCallbackRequest;

/**
 * 任务执行结果回调接收器抽象。
 * <p>
 * 远端业务微服务默认通过 {@link com.cudx.cloud.api.job.client.JobCallbackClient} 发起 HTTP 回调；
 * 调度中心自身（{@code cudx-job-service}）可注册本地实现直接更新日志表，避免 HTTP 自调回环。
 */
@FunctionalInterface
public interface JobCallbackSink {

    /**
     * 处理任务执行状态或最终结果回调。
     *
     * @param request 回调请求体
     */
    void report(JobCallbackRequest request);
}
