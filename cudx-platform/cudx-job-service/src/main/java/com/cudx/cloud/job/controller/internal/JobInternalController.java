package com.cudx.cloud.job.controller.internal;

import com.cudx.cloud.api.job.config.CudxJobExecutorProperties;
import com.cudx.cloud.api.job.dto.JobCallbackRequest;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.job.enums.JobErrorCode;
import com.cudx.cloud.job.service.JobLogService;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Objects;

/**
 * 定时任务调度中心内部接口控制器（仅供业务微服务执行器内网回调，网关已拦截 {@code /api/v1/jobs/internal/**}）。
 */
@Hidden
@RestController
@RequestMapping("/jobs/internal")
public class JobInternalController {

    private final JobLogService jobLogService;
    private final CudxJobExecutorProperties executorProperties;

    /**
     * 构造调度中心内部控制器。
     *
     * @param jobLogService      任务执行日志服务
     * @param executorProperties 执行器共享令牌配置
     */
    public JobInternalController(
            JobLogService jobLogService,
            CudxJobExecutorProperties executorProperties
    ) {
        this.jobLogService = jobLogService;
        this.executorProperties = executorProperties;
    }

    /**
     * 接收业务微服务执行器回报的任务状态与执行结果。
     *
     * @param jobToken 内部共享鉴权令牌（{@code X-Job-Token}）
     * @param request  回调载荷
     * @return 统一响应结果
     */
    @PostMapping("/callback")
    public R<Void> callback(
            @RequestHeader(value = "X-Job-Token", required = false) String jobToken,
            @RequestBody JobCallbackRequest request
    ) {
        String expected = executorProperties.getAccessToken();
        if (StringUtils.hasText(expected) && !Objects.equals(expected, jobToken)) {
            // 非法的定时任务内部回调令牌
            throw BusinessException.of(JobErrorCode.INTERNAL_CALLBACK_TOKEN_INVALID);
        }
        jobLogService.handleCallback(request);
        return R.ok();
    }
}
