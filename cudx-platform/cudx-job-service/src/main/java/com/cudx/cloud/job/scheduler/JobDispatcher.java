package com.cudx.cloud.job.scheduler;

import cn.hutool.core.util.IdUtil;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.api.job.config.CudxJobExecutorMetadataPostProcessor;
import com.cudx.cloud.api.job.config.CudxJobExecutorProperties;
import com.cudx.cloud.api.job.dto.JobExecuteRequest;
import com.cudx.cloud.api.job.dto.JobHandlerMeta;
import com.cudx.cloud.api.job.dto.JobKillRequest;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.job.dto.ExecutorServiceVO;
import com.cudx.cloud.job.entity.JobInfoEntity;
import com.cudx.cloud.job.entity.JobLogEntity;
import com.cudx.cloud.job.enums.JobExecutorType;
import com.cudx.cloud.api.job.enums.JobBlockStrategy;
import com.cudx.cloud.api.job.enums.JobHandleStatus;
import com.cudx.cloud.api.job.enums.JobTriggerType;
import com.cudx.cloud.job.enums.JobRouteStrategy;
import com.cudx.cloud.job.enums.JobTriggerStatus;
import com.cudx.cloud.job.mapper.JobLogMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 定时任务执行分发器。
 * <p>
 * 负责结合 Nacos {@link DiscoveryClient} 按路由策略选取目标健康实例，
 * 下发 {@code BEAN}（{@code @CudxJob}）或 {@code HTTP} 任务请求，并记录初始执行日志。
 */
@Component
public class JobDispatcher {

    private static final Logger log = LoggerFactory.getLogger(JobDispatcher.class);
    private static final ParameterizedTypeReference<R<String>> R_STRING_TYPE = new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<R<Boolean>> R_BOOLEAN_TYPE = new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<R<List<JobHandlerMeta>>> R_HANDLERS_TYPE = new ParameterizedTypeReference<>() {};

    private final DiscoveryClient discoveryClient;
    private final JobLogMapper jobLogMapper;
    private final CudxJobExecutorProperties executorProperties;
    private final JobAlarmService alarmService;
    private final RestClient directRestClient;
    private final Map<UUID, AtomicInteger> roundRobinCounters = new ConcurrentHashMap<>();

    /**
     * 构造任务执行分发器。
     *
     * @param discoveryClient    Nacos 服务发现客户端
     * @param jobLogMapper       任务日志 Mapper
     * @param executorProperties 执行器内部鉴权配置
     * @param alarmService       失败告警服务
     */
    public JobDispatcher(
            DiscoveryClient discoveryClient,
            JobLogMapper jobLogMapper,
            CudxJobExecutorProperties executorProperties,
            JobAlarmService alarmService
    ) {
        this.discoveryClient = discoveryClient;
        this.jobLogMapper = jobLogMapper;
        this.executorProperties = executorProperties;
        this.alarmService = alarmService;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(15));
        this.directRestClient = RestClient.builder().requestFactory(factory).build();
    }

    /**
     * 定时任务调度请求上下文。
     *
     * @param job           任务定义
     * @param triggerType   触发方式（CRON / MANUAL / RETRY）
     * @param overrideParam 临时覆盖参数（为空则使用任务默认参数）
     * @param triggerUserId 手动触发操作人（自动调度时为空）
     * @param retryAttempt  当前重试次数（首次为 0）
     * @param claimedLog    调度中心在行锁裁决事务内预认领的执行日志（可为空）
     */
    public record DispatchCommand(
            JobInfoEntity job,
            JobTriggerType triggerType,
            String overrideParam,
            UUID triggerUserId,
            int retryAttempt,
            JobLogEntity claimedLog
    ) {
        /**
         * 兼容旧 5 参构造器（未预认领日志时由派发器自行初始化）。
         */
        public DispatchCommand(
                JobInfoEntity job,
                JobTriggerType triggerType,
                String overrideParam,
                UUID triggerUserId,
                int retryAttempt
        ) {
            this(job, triggerType, overrideParam, triggerUserId, retryAttempt, null);
        }
    }

    /**
     * 分片参数。
     */
    private record ShardSpec(int shardIndex, int shardTotal) {
        static final ShardSpec SINGLE = new ShardSpec(0, 1);
    }

    /**
     * 触发一次定时任务执行（支持自动路由、分片广播、手动覆盖参数与重试计数）。
     *
     * @param command 调度请求上下文
     * @return 生成的首条执行日志 ID
     */
    public UUID dispatch(DispatchCommand command) {
        JobInfoEntity job = command.job();
        String effectiveParam = StringUtils.hasText(command.overrideParam()) ? command.overrideParam() : job.getJobParam();
        DispatchCommand resolved = new DispatchCommand(
                job, command.triggerType(), effectiveParam, command.triggerUserId(),
                command.retryAttempt(), command.claimedLog());
        String executorType = StringUtils.hasText(job.getExecutorType())
                ? job.getExecutorType().trim().toUpperCase(Locale.ROOT)
                : JobExecutorType.BEAN.name();

        if (JobExecutorType.HTTP.name().equals(executorType)) {
            return dispatchHttpJob(resolved);
        }
        return dispatchBeanJob(resolved);
    }

    /**
     * 向指定执行器实例发送任务终止指令。
     *
     * @param jobLog 执行日志记录
     * @return 远端是否确认中断
     */
    public boolean killRemote(JobLogEntity jobLog) {
        if (jobLog == null || !StringUtils.hasText(jobLog.getExecutorAddress())
                || !jobLog.getExecutorAddress().startsWith("http")) {
            return false;
        }
        try {
            String url = jobLog.getExecutorAddress() + "/api/v1/job-executor/kill";
            R<Boolean> resp = directRestClient.post()
                    .uri(url)
                    .header("X-Job-Token", executorProperties.getAccessToken())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new JobKillRequest(jobLog.getJobId(), jobLog.getId()))
                    .retrieve()
                    .body(R_BOOLEAN_TYPE);
            return resp != null && Boolean.TRUE.equals(resp.data());
        } catch (Exception ex) {
            log.warn("Failed to kill remote job logId={} at {}: {}",
                    jobLog.getId(), jobLog.getExecutorAddress(), ex.getMessage());
            return false;
        }
    }

    /**
     * 从 Nacos 发现全部在线微服务并探测其已注册的 {@code @CudxJob} 处理器清单。
     *
     * @return 在线执行器视图列表
     */
    public List<ExecutorServiceVO> discoverExecutors() {
        List<String> services = discoveryClient.getServices();
        if (services == null || services.isEmpty()) {
            return Collections.emptyList();
        }
        List<ExecutorServiceVO> result = new ArrayList<>();
        for (String service : services) {
            if (!StringUtils.hasText(service) || "cudx-gateway".equalsIgnoreCase(service)) {
                continue;
            }
            List<ServiceInstance> instances = discoveryClient.getInstances(service);
            if (instances == null || instances.isEmpty()) {
                continue;
            }
            List<ServiceInstance> executorInstances = instances.stream()
                    .filter(this::isJobExecutorInstance)
                    .toList();
            if (executorInstances.isEmpty()) {
                continue;
            }
            List<String> addresses = executorInstances.stream()
                    .map(i -> i.getHost() + ":" + i.getPort())
                    .toList();
            List<JobHandlerMeta> handlers = fetchHandlers(executorInstances.get(0));
            result.add(new ExecutorServiceVO(service, executorInstances.size(), addresses, handlers));
        }
        result.sort(Comparator.comparing(ExecutorServiceVO::serviceName));
        return result;
    }

    private UUID dispatchBeanJob(DispatchCommand cmd) {
        JobInfoEntity job = cmd.job();
        List<ServiceInstance> instances = StringUtils.hasText(job.getServiceName())
                ? discoveryClient.getInstances(job.getServiceName().trim())
                : Collections.emptyList();

        if (instances == null || instances.isEmpty()) {
            String errMsg = "未发现服务 [" + job.getServiceName() + "] 的可用健康实例";
            JobLogEntity failedLog = resolveOrInsertLog(cmd, ShardSpec.SINGLE, null, true);
            updateTriggerFailure(failedLog, errMsg);
            alarmService.sendFailureAlarm(job, failedLog, errMsg);
            return failedLog.getId();
        }

        JobRouteStrategy strategy = parseRouteStrategy(job.getRouteStrategy());
        if (strategy == JobRouteStrategy.SHARDING_BROADCAST) {
            int total = instances.size();
            UUID firstLogId = null;
            for (int i = 0; i < total; i++) {
                UUID id = sendToSingleInstance(cmd, instances.get(i), new ShardSpec(i, total), i == 0);
                if (firstLogId == null) {
                    firstLogId = id;
                }
            }
            return firstLogId;
        }

        if (strategy == JobRouteStrategy.FAILOVER) {
            return dispatchWithFailover(cmd, instances);
        }

        ServiceInstance target = selectSingleInstance(job.getId(), instances, strategy);
        return sendToSingleInstance(cmd, target, ShardSpec.SINGLE, true);
    }

    private UUID dispatchWithFailover(DispatchCommand cmd, List<ServiceInstance> instances) {
        JobInfoEntity job = cmd.job();
        JobLogEntity logEntity = resolveOrInsertLog(cmd, ShardSpec.SINGLE, null, true);

        StringBuilder errorTrace = new StringBuilder();
        for (ServiceInstance instance : instances) {
            String baseUrl = instance.getUri().toString();
            try {
                String ack = postRunRequest(baseUrl, cmd, logEntity, ShardSpec.SINGLE);
                updateTriggerSuccess(logEntity.getId(), baseUrl, "FAILOVER 命中节点 " + baseUrl + "：" + ack);
                return logEntity.getId();
            } catch (Exception ex) {
                if (!isDefinitelyNotDelivered(ex)) {
                    // 读超时或响应中断时首个实例可能已受理，禁止自动切换下一实例以免重复执行
                    String unknownMsg = "FAILOVER 节点 [" + baseUrl + "] 响应异常（投递结果待确认，已停止切换其他实例）：" + ex.getMessage();
                    log.warn("FAILOVER node {} uncertain delivery for jobCode={}, logId={}: {}",
                            baseUrl, job.getJobCode(), logEntity.getId(), ex.getMessage());
                    updateTriggerUnknown(logEntity, baseUrl, unknownMsg);
                    alarmService.sendFailureAlarm(job, logEntity, unknownMsg);
                    return logEntity.getId();
                }
                log.warn("FAILOVER node {} unreachable for jobCode={}: {}", baseUrl, job.getJobCode(), ex.getMessage());
                errorTrace.append("[").append(baseUrl).append("] ").append(ex.getMessage()).append("; ");
            }
        }

        String finalErr = "FAILOVER 遍历全部 " + instances.size() + " 个实例均不可达：" + errorTrace;
        updateTriggerFailure(logEntity, finalErr);
        alarmService.sendFailureAlarm(job, logEntity, finalErr);
        return logEntity.getId();
    }

    private UUID sendToSingleInstance(DispatchCommand cmd, ServiceInstance instance, ShardSpec shard, boolean allowReuse) {
        JobInfoEntity job = cmd.job();
        String baseUrl = instance.getUri().toString();
        JobLogEntity logEntity = resolveOrInsertLog(cmd, shard, baseUrl, allowReuse);

        try {
            String ack = postRunRequest(baseUrl, cmd, logEntity, shard);
            updateTriggerSuccess(logEntity.getId(), baseUrl, ack);
        } catch (Exception ex) {
            if (!isDefinitelyNotDelivered(ex)) {
                String unknownMsg = "触发执行器节点 [" + baseUrl + "] 回执异常（投递结果待确认）：" + ex.getMessage();
                log.warn("Job dispatch uncertain delivery (jobCode={}, logId={}): {}", job.getJobCode(), logEntity.getId(), unknownMsg);
                updateTriggerUnknown(logEntity, baseUrl, unknownMsg);
                alarmService.sendFailureAlarm(job, logEntity, unknownMsg);
            } else {
                String err = "触发执行器节点 [" + baseUrl + "] 失败：" + ex.getMessage();
                log.warn("Job dispatch failed (jobCode={}, logId={}): {}", job.getJobCode(), logEntity.getId(), err);
                updateTriggerFailure(logEntity, err);
                alarmService.sendFailureAlarm(job, logEntity, err);
            }
        }
        return logEntity.getId();
    }

    /**
     * 复用调度中心行锁事务已预认领的执行日志；若未预认领（如手动触发或广播分片非首片），则新建并插入日志。
     */
    private JobLogEntity resolveOrInsertLog(
            DispatchCommand cmd,
            ShardSpec shard,
            String executorAddress,
            boolean allowReuse
    ) {
        if (allowReuse && cmd.claimedLog() != null) {
            JobLogEntity claimed = cmd.claimedLog();
            claimed.setShardIndex(shard.shardIndex());
            claimed.setShardTotal(shard.shardTotal());
            if (StringUtils.hasText(executorAddress)) {
                claimed.setExecutorAddress(executorAddress);
            }
            jobLogMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                    .eq(JobLogEntity::getId, claimed.getId())
                    .set(JobLogEntity::getShardIndex, shard.shardIndex())
                    .set(JobLogEntity::getShardTotal, shard.shardTotal())
                    .set(StringUtils.hasText(executorAddress), JobLogEntity::getExecutorAddress, executorAddress));
            return claimed;
        }
        JobLogEntity logEntity = initLog(cmd, shard);
        if (StringUtils.hasText(executorAddress)) {
            logEntity.setExecutorAddress(executorAddress);
        }
        jobLogMapper.insert(logEntity);
        return logEntity;
    }

    /**
     * 判断异常链是否明确表明请求尚未送达目标执行器（仅此类异常允许 FAILOVER 安全切换下一实例）。
     */
    static boolean isDefinitelyNotDelivered(Throwable ex) {
        Throwable cur = ex;
        while (cur != null) {
            if (cur instanceof ConnectException
                    || cur instanceof UnknownHostException
                    || cur instanceof NoRouteToHostException) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }

    /**
     * 标记日志为投递结果待确认（UNKNOWN），防止未确认送达的调度被误判为可安全重投。
     */
    private void updateTriggerUnknown(JobLogEntity logEntity, String executorAddress, String msg) {
        logEntity.setExecutorAddress(executorAddress);
        logEntity.setTriggerStatus(JobTriggerStatus.UNKNOWN.name());
        logEntity.setTriggerMsg(msg);
        jobLogMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                .eq(JobLogEntity::getId, logEntity.getId())
                .set(StringUtils.hasText(executorAddress), JobLogEntity::getExecutorAddress, executorAddress)
                .set(JobLogEntity::getTriggerStatus, JobTriggerStatus.UNKNOWN.name())
                .set(JobLogEntity::getTriggerMsg, msg));
    }

    /**
     * 仅局部更新调度成功相关字段，避免与执行器异步回调并发执行 {@code updateById} 时互相覆盖状态。
     *
     * @param logId           执行日志 ID
     * @param executorAddress 命中的执行器地址
     * @param triggerMsg      调度受理回执消息
     */
    private void updateTriggerSuccess(UUID logId, String executorAddress, String triggerMsg) {
        jobLogMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                .eq(JobLogEntity::getId, logId)
                .set(JobLogEntity::getExecutorAddress, executorAddress)
                .set(JobLogEntity::getTriggerStatus, JobTriggerStatus.SUCCESS.name())
                .set(JobLogEntity::getTriggerMsg, triggerMsg));
    }

    /**
     * 局部更新调度失败状态与终止信息，并同步填充内存对象供告警服务消费。
     *
     * @param logEntity 日志实体
     * @param errorMsg  调度失败原因
     */
    private void updateTriggerFailure(JobLogEntity logEntity, String errorMsg) {
        OffsetDateTime now = OffsetDateTime.now();
        logEntity.setTriggerStatus(JobTriggerStatus.FAILED.name());
        logEntity.setTriggerMsg(errorMsg);
        logEntity.setHandleStatus(JobHandleStatus.FAILED.name());
        logEntity.setHandleMsg(errorMsg);
        logEntity.setHandleEndTime(now);
        logEntity.setDurationMs(0L);
        jobLogMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                .eq(JobLogEntity::getId, logEntity.getId())
                .set(JobLogEntity::getTriggerStatus, JobTriggerStatus.FAILED.name())
                .set(JobLogEntity::getTriggerMsg, errorMsg)
                .set(JobLogEntity::getHandleStatus, JobHandleStatus.FAILED.name())
                .set(JobLogEntity::getHandleMsg, errorMsg)
                .set(JobLogEntity::getHandleEndTime, now)
                .set(JobLogEntity::getDurationMs, 0L));
    }

    private String postRunRequest(String baseUrl, DispatchCommand cmd, JobLogEntity logEntity, ShardSpec shard) {
        JobInfoEntity job = cmd.job();
        JobExecuteRequest req = new JobExecuteRequest(
                job.getId(),
                logEntity.getId(),
                job.getJobCode(),
                job.getHandlerName(),
                cmd.overrideParam(),
                shard.shardIndex(),
                shard.shardTotal(),
                job.getTimeoutSeconds() != null ? job.getTimeoutSeconds() : 60,
                JobBlockStrategy.parseOrDefault(job.getBlockStrategy()),
                logEntity.getTraceId()
        );
        R<String> resp = directRestClient.post()
                .uri(baseUrl + "/api/v1/job-executor/run")
                .header("X-Job-Token", executorProperties.getAccessToken())
                .header("X-Trace-Id", logEntity.getTraceId())
                .contentType(MediaType.APPLICATION_JSON)
                .body(req)
                .retrieve()
                .body(R_STRING_TYPE);
        if (resp == null || resp.code() != 0) {
            throw new IllegalStateException(resp != null ? resp.message() : "执行器返回空响应");
        }
        return StringUtils.hasText(resp.data()) ? resp.data() : "已受理";
    }

    private UUID dispatchHttpJob(DispatchCommand cmd) {
        JobInfoEntity job = cmd.job();
        String param = cmd.overrideParam();
        JobLogEntity logEntity = resolveOrInsertLog(cmd, ShardSpec.SINGLE, job.getHandlerName(), true);
        logEntity.setHandleStartTime(OffsetDateTime.now());

        long startMs = System.currentTimeMillis();
        try {
            String responseBody = directRestClient.post()
                    .uri(job.getHandlerName())
                    .header("X-Trace-Id", logEntity.getTraceId())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(StringUtils.hasText(param) ? param : "{}")
                    .retrieve()
                    .body(String.class);
            OffsetDateTime end = OffsetDateTime.now();
            logEntity.setTriggerStatus(JobTriggerStatus.SUCCESS.name());
            logEntity.setTriggerMsg("HTTP POST 调度成功");
            logEntity.setHandleStatus(JobHandleStatus.SUCCESS.name());
            logEntity.setHandleEndTime(end);
            logEntity.setDurationMs(System.currentTimeMillis() - startMs);
            logEntity.setHandleMsg(responseBody != null && responseBody.length() > 4000
                    ? responseBody.substring(0, 4000) + "... [响应已截断]"
                    : (responseBody != null ? responseBody : "HTTP 200 OK"));
            jobLogMapper.updateById(logEntity);
        } catch (Exception ex) {
            OffsetDateTime end = OffsetDateTime.now();
            String err = "HTTP 任务调用失败：" + ex.getMessage();
            log.warn("HTTP job dispatch failed (jobCode={}, logId={}): {}", job.getJobCode(), logEntity.getId(), ex.getMessage());
            logEntity.setTriggerStatus(JobTriggerStatus.FAILED.name());
            logEntity.setTriggerMsg(err);
            logEntity.setHandleStatus(JobHandleStatus.FAILED.name());
            logEntity.setHandleEndTime(end);
            logEntity.setDurationMs(System.currentTimeMillis() - startMs);
            logEntity.setHandleMsg(err);
            jobLogMapper.updateById(logEntity);
            alarmService.sendFailureAlarm(job, logEntity, err);
        }
        return logEntity.getId();
    }

    private JobLogEntity initLog(DispatchCommand cmd, ShardSpec shard) {
        JobInfoEntity job = cmd.job();
        JobLogEntity entity = new JobLogEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(StringUtils.hasText(job.getTenantId()) ? job.getTenantId() : TenantConstants.DEFAULT_TENANT);
        entity.setJobId(job.getId());
        entity.setJobCode(job.getJobCode());
        entity.setJobName(job.getJobName());
        entity.setTriggerType((cmd.triggerType() != null ? cmd.triggerType() : JobTriggerType.CRON).name());
        entity.setTriggerUserId(cmd.triggerUserId());
        entity.setTraceId(IdUtil.getSnowflakeNextIdStr());
        entity.setHandlerName(job.getHandlerName());
        entity.setJobParam(cmd.overrideParam());
        entity.setShardIndex(shard.shardIndex());
        entity.setShardTotal(shard.shardTotal());
        entity.setRetryAttempt(cmd.retryAttempt());
        entity.setTriggerTime(OffsetDateTime.now());
        entity.setTriggerStatus(JobTriggerStatus.PENDING.name());
        entity.setHandleStatus(JobHandleStatus.WAITING.name());
        return entity;
    }

    private ServiceInstance selectSingleInstance(UUID jobId, List<ServiceInstance> instances, JobRouteStrategy strategy) {
        if (instances.size() == 1 || strategy == JobRouteStrategy.FIRST) {
            return instances.get(0);
        }
        if (strategy == JobRouteStrategy.RANDOM) {
            return instances.get(ThreadLocalRandom.current().nextInt(instances.size()));
        }
        int idx = Math.floorMod(
                roundRobinCounters.computeIfAbsent(jobId, k -> new AtomicInteger(0)).getAndIncrement(),
                instances.size()
        );
        return instances.get(idx);
    }

    private JobRouteStrategy parseRouteStrategy(String raw) {
        if (!StringUtils.hasText(raw)) {
            return JobRouteStrategy.ROUND_ROBIN;
        }
        try {
            return JobRouteStrategy.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return JobRouteStrategy.ROUND_ROBIN;
        }
    }

    /**
     * 判断服务实例是否通过注册元数据声明已启用定时任务执行器端点。
     *
     * @param instance 服务实例
     * @return {@code true} 表示支持 {@code /api/v1/job-executor/**}
     */
    private boolean isJobExecutorInstance(ServiceInstance instance) {
        Map<String, String> metadata = instance.getMetadata();
        if (metadata == null || metadata.isEmpty()) {
            return false;
        }
        return "true".equalsIgnoreCase(metadata.get(CudxJobExecutorMetadataPostProcessor.EXECUTOR_METADATA_KEY));
    }

    private List<JobHandlerMeta> fetchHandlers(ServiceInstance instance) {
        try {
            R<List<JobHandlerMeta>> resp = directRestClient.get()
                    .uri(instance.getUri().toString() + "/api/v1/job-executor/handlers")
                    .header("X-Job-Token", executorProperties.getAccessToken())
                    .retrieve()
                    .body(R_HANDLERS_TYPE);
            return resp != null && resp.data() != null ? resp.data() : Collections.emptyList();
        } catch (Exception ex) {
            log.warn("Failed to fetch job handlers from executor {}: {}", instance.getUri(), ex.getMessage());
            return Collections.emptyList();
        }
    }
}
