package com.cudx.cloud.api.job.executor;

import com.cudx.cloud.api.job.config.CudxJobExecutorProperties;
import com.cudx.cloud.api.job.dto.JobExecuteRequest;
import com.cudx.cloud.api.job.dto.JobHandlerMeta;
import com.cudx.cloud.api.job.dto.JobKillRequest;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Objects;

/**
 * 定时任务执行器统一内部端点。
 * <p>
 * 由 {@code cudx-job-api} 自动装配到引入该依赖的业务微服务中，仅供 {@code cudx-job-service}
 * 在内网通过 Nacos 实例直连调用；外网访问已被网关 {@code blocked-internal-paths} 拦截。
 */
@Hidden
@RestController
@RequestMapping("/job-executor")
public class CudxJobExecutorController {

    private final JobExecutionEngine executionEngine;
    private final JobHandlerRegistry handlerRegistry;
    private final CudxJobExecutorProperties properties;

    /**
     * 构造执行器内部控制器。
     *
     * @param executionEngine 执行引擎
     * @param handlerRegistry 处理器注册表
     * @param properties      执行器配置属性
     */
    public CudxJobExecutorController(
            JobExecutionEngine executionEngine,
            JobHandlerRegistry handlerRegistry,
            CudxJobExecutorProperties properties
    ) {
        this.executionEngine = executionEngine;
        this.handlerRegistry = handlerRegistry;
        this.properties = properties;
    }

    /**
     * 接收调度中心下发的任务触发请求，校验令牌后立即异步执行。
     *
     * @param jobToken 内部共享鉴权令牌
     * @param request  执行请求体
     * @return 受理结果消息
     */
    @PostMapping("/run")
    public R<String> run(
            @RequestHeader(value = "X-Job-Token", required = false) String jobToken,
            @RequestBody JobExecuteRequest request
    ) {
        verifyToken(jobToken);
        return R.ok(executionEngine.submit(request));
    }

    /**
     * 终止指定执行日志对应的运行中任务。
     *
     * @param jobToken 内部共享鉴权令牌
     * @param request  终止请求体
     * @return 是否成功触发中断
     */
    @PostMapping("/kill")
    public R<Boolean> kill(
            @RequestHeader(value = "X-Job-Token", required = false) String jobToken,
            @RequestBody JobKillRequest request
    ) {
        verifyToken(jobToken);
        return R.ok(request != null && executionEngine.kill(request.logId()));
    }

    /**
     * 查询当前微服务已注册的全部 {@code @CudxJob} 处理器元数据。
     *
     * @param jobToken 内部共享鉴权令牌
     * @return 处理器元数据清单
     */
    @GetMapping("/handlers")
    public R<List<JobHandlerMeta>> listHandlers(
            @RequestHeader(value = "X-Job-Token", required = false) String jobToken
    ) {
        verifyToken(jobToken);
        return R.ok(handlerRegistry.listMeta());
    }

    /**
     * 校验调度中心回调请求头中的内部访问令牌，不匹配时抛出 403 业务异常。
     *
     * @param incomingToken 请求头传入的调度令牌
     */
    private void verifyToken(String incomingToken) {
        String expected = properties.getAccessToken();
        if (StringUtils.hasText(expected) && !Objects.equals(expected, incomingToken)) {
            throw BusinessException.forbidden("非法的定时任务内部调度令牌");
        }
    }
}
