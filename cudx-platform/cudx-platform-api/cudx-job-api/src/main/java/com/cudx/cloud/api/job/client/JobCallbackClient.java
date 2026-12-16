package com.cudx.cloud.api.job.client;

import com.cudx.cloud.api.job.dto.JobCallbackRequest;
import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/**
 * 定时任务执行器结果回调声明式客户端。
 * <p>
 * 由业务微服务中的 {@code cudx-job-api} 执行引擎在任务执行状态变更或完成后，
 * 通过 Nacos 负载均衡回调 {@code cudx-job-service} 内部接口。
 */
@HttpExchange(url = "http://cudx-job-service/api/v1/jobs/internal")
public interface JobCallbackClient {

    /**
     * 向调度中心回报任务执行结果。
     *
     * @param jobToken 内部共享鉴权令牌
     * @param request  回调载荷
     * @return 统一响应结果
     */
    @PostExchange("/callback")
    R<Void> reportCallback(
            @RequestHeader(value = "X-Job-Token", required = false) String jobToken,
            @RequestBody JobCallbackRequest request
    );
}
