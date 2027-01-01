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
import com.cudx.cloud.api.job.model.JobLogText;
import com.cudx.cloud.api.job.enums.JobTriggerType;
import com.cudx.cloud.job.enums.JobRouteStrategy;
import com.cudx.cloud.job.enums.JobTriggerStatus;
import com.cudx.cloud.job.mapper.JobLogMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.ConcurrentLruCache;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.ConnectException;
import java.nio.charset.StandardCharsets;
import java.net.HttpURLConnection;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 定时任务执行分发器。
 * <p>
 * 负责结合 Nacos {@link DiscoveryClient} 按路由策略选取目标健康实例，
 * 下发 {@code BEAN}（{@code @CudxJob}）或 {@code HTTP} 任务请求，并记录初始执行日志。
 */
@Component
public class JobDispatcher {

    /** HTTP 执行结果在日志中保留的最大字符数。 */
    private static final int HTTP_RESULT_LIMIT = 4000;
    /** 每个调度实例保留的活跃任务轮询计数上限。 */
    static final int ROUND_ROBIN_CAPACITY = 4096;
    private static final Logger log = LoggerFactory.getLogger(JobDispatcher.class);
    private static final ParameterizedTypeReference<R<String>> R_STRING_TYPE = new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<R<Boolean>> R_BOOLEAN_TYPE = new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<R<List<JobHandlerMeta>>> R_HANDLERS_TYPE = new ParameterizedTypeReference<>() {};

    private final DiscoveryClient discoveryClient;
    private final JobLogMapper jobLogMapper;
    private final CudxJobExecutorProperties executorProperties;
    private final JobAlarmService alarmService;
    private final RestClient directRestClient;

    /** 同步 HTTP 任务共享连接池，禁止重定向改变调度目标。 */
    private final HttpClient taskClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    // 按任务编号分散初始位置，避免频繁淘汰时所有新任务都落到首节点。
    private final ConcurrentLruCache<UUID, AtomicInteger> roundRobinCounters =
            new ConcurrentLruCache<>(ROUND_ROBIN_CAPACITY, id -> new AtomicInteger(id.hashCode()));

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
        this.directRestClient = RestClient.builder().requestFactory(requestFactory(15))
                .defaultStatusHandler(status -> !status.is2xxSuccessful(), (request, response) -> {
                    var status = response.getStatusCode();
                    throw new RestClientResponseException("HTTP " + status.value(), status, "", null, null, null);
                })
                .build();
    }

    /** 服务停止时释放 HTTP 任务的连接和未完成请求。 */
    @PreDestroy
    void closeTaskClient() {
        taskClient.shutdownNow();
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
                || jobLog.getExecutorAddress().equals(jobLog.getHandlerName())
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
            return resp != null && resp.code() == 0 && Boolean.TRUE.equals(resp.data());
        } catch (Exception ex) {
            log.warn("向远端执行器发送任务终止指令失败: logId={}, executorAddress={}, reason={}",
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
            List<ServiceInstance> instances;
            try {
                instances = discoveryClient.getInstances(service);
            } catch (RuntimeException ex) {
                log.warn("查询服务实例失败，跳过当前服务，服务名={}", service, ex);
                continue;
            }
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
            List<JobHandlerMeta> handlers = fetchHandlers(executorInstances);
            result.add(new ExecutorServiceVO(service, executorInstances.size(), addresses, handlers));
        }
        result.sort(Comparator.comparing(ExecutorServiceVO::serviceName));
        return result;
    }

    /**
     * 分派 BEAN 模式任务：发现健康执行器实例后，按分片广播、故障转移或单节点路由策略下发执行请求。
     *
     * @param cmd 调度请求上下文
     * @return 首条执行日志 ID
     */
    private UUID dispatchBeanJob(DispatchCommand cmd) {
        JobInfoEntity job = cmd.job();
        List<ServiceInstance> instances;
        try {
            instances = StringUtils.hasText(job.getServiceName())
                    ? discoveryClient.getInstances(job.getServiceName().trim())
                    : Collections.emptyList();
        } catch (RuntimeException ex) {
            // 发现阶段未对执行器发请求，按未送达处理。
            log.warn("发现任务执行器失败，任务编号={}", job.getId(), ex);
            instances = List.of();
        }

        instances = instances == null ? List.of() : instances.stream().filter(this::isJobExecutorInstance).toList();
        JobLogEntity claimed = cmd.claimedLog();
        boolean retry = cmd.triggerType() == JobTriggerType.RETRY && claimed != null;
        ShardSpec shard = retry ? new ShardSpec(claimed.getShardIndex(), claimed.getShardTotal()) : ShardSpec.SINGLE;
        if (instances.isEmpty()) {
            String errMsg = "未发现服务 [" + job.getServiceName() + "] 的可用健康实例";
            JobLogEntity failedLog = resolveOrInsertLog(cmd, shard, null, true);
            if (updateTriggerFailure(job, failedLog, errMsg)) {
                alarmService.sendFailureAlarm(job, failedLog, errMsg);
            }
            return failedLog.getId();
        }

        JobRouteStrategy strategy = parseRouteStrategy(job.getRouteStrategy());
        if (strategy == JobRouteStrategy.SHARDING_BROADCAST) {
            if (retry) {
                // 节点数可能发生变化，选择一个可用节点并保留原分片编号及总数，禁止整批重播。
                ServiceInstance target = instances.get(Math.floorMod(shard.shardIndex(), instances.size()));
                return sendToSingleInstance(cmd, target, shard, true);
            }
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

    /**
     * 按故障转移（FAILOVER）策略依次尝试各健康实例，仅在明确未送达时才切换下一节点，避免不确定超时导致重复执行。
     *
     * @param cmd       调度请求上下文
     * @param instances 候选健康服务实例列表
     * @return 执行日志 ID
     */
    private UUID dispatchWithFailover(DispatchCommand cmd, List<ServiceInstance> instances) {
        JobInfoEntity job = cmd.job();
        JobLogEntity logEntity = resolveOrInsertLog(cmd, ShardSpec.SINGLE, null, true);

        for (ServiceInstance instance : instances) {
            String baseUrl = instance.getUri().toString();
            if (!prepareDelivery(logEntity, baseUrl)) {
                return logEntity.getId();
            }
            String ack;
            try {
                ack = postRunRequest(baseUrl, cmd, logEntity, ShardSpec.SINGLE);
            } catch (Exception ex) {
                if (!isDefinitelyNotDelivered(ex)) {
                    // 读超时或响应中断时首个实例可能已受理，禁止自动切换下一实例以免重复执行
                    String unknownMsg = "执行器响应异常，投递结果待确认，已停止切换其他实例";
                    log.warn("故障转移节点投递结果待确认，已停止切换其他实例: baseUrl={}, jobCode={}, logId={}, reason={}",
                            baseUrl, job.getJobCode(), logEntity.getId(), ex.getMessage());
                    if (updateTriggerUnknown(logEntity, baseUrl, unknownMsg)) {
                        alarmService.sendFailureAlarm(job, logEntity, unknownMsg);
                    }
                    return logEntity.getId();
                }
                log.warn("故障转移节点不可达，继续尝试下一实例: baseUrl={}, jobCode={}, reason={}", baseUrl, job.getJobCode(), ex.getMessage());
                continue;
            }
            // 持久化回执失败不能解释为连接失败，更不能据此向下一节点重发。
            updateTriggerSuccess(logEntity.getId(), baseUrl, "故障转移派发成功：" + ack);
            return logEntity.getId();
        }

        String finalErr = "FAILOVER 遍历全部 " + instances.size() + " 个实例均不可达";
        if (updateTriggerFailure(job, logEntity, finalErr)) {
            alarmService.sendFailureAlarm(job, logEntity, finalErr);
        }
        return logEntity.getId();
    }

    /**
     * 向单个执行器实例投递任务执行请求，并按投递结果更新日志状态与触发失败告警。
     *
     * @param cmd        调度请求上下文
     * @param instance   目标服务实例
     * @param shard      分片参数
     * @param allowReuse 是否允许复用调度中心预认领日志
     * @return 执行日志 ID
     */
    private UUID sendToSingleInstance(DispatchCommand cmd, ServiceInstance instance, ShardSpec shard, boolean allowReuse) {
        JobInfoEntity job = cmd.job();
        String baseUrl = instance.getUri().toString();
        JobLogEntity logEntity = resolveOrInsertLog(cmd, shard, baseUrl, allowReuse);
        if (!prepareDelivery(logEntity, baseUrl)) {
            return logEntity.getId();
        }

        String ack;
        try {
            ack = postRunRequest(baseUrl, cmd, logEntity, shard);
        } catch (Exception ex) {
            if (!isDefinitelyNotDelivered(ex)) {
                String unknownMsg = "执行器回执异常，投递结果待确认";
                log.warn("任务派发回执异常，投递结果待确认: jobCode={}, logId={}, reason={}", job.getJobCode(), logEntity.getId(), ex.getClass().getSimpleName());
                if (updateTriggerUnknown(logEntity, baseUrl, unknownMsg)) {
                    alarmService.sendFailureAlarm(job, logEntity, unknownMsg);
                }
            } else {
                String err = "无法连接任务执行器";
                log.warn("任务派发失败: jobCode={}, logId={}, reason={}", job.getJobCode(), logEntity.getId(), ex.getClass().getSimpleName());
                if (updateTriggerFailure(job, logEntity, err)) {
                    alarmService.sendFailureAlarm(job, logEntity, err);
                }
            }
            return logEntity.getId();
        }
        updateTriggerSuccess(logEntity.getId(), baseUrl, ack);
        return logEntity.getId();
    }

    /**
     * 复用调度中心行锁事务已预认领的执行日志；若未预认领（如手动触发或广播分片非首片），则新建并插入日志。
     *
     * @param cmd             调度请求上下文
     * @param shard           分片参数
     * @param executorAddress 目标执行器地址（可为空）
     * @param allowReuse      是否允许复用预认领日志
     * @return 复用或新建后的任务执行日志实体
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
     * 发送前确认日志仍待执行，同时记录实际目标，供执行中终止操作使用。
     *
     * @param entry 执行日志
     * @param address 本次投递目标
     * @return 日志仍可派发时返回真
     */
    private boolean prepareDelivery(JobLogEntity entry, String address) {
        return jobLogMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                .eq(JobLogEntity::getId, entry.getId())
                .eq(JobLogEntity::getHandleStatus, JobHandleStatus.WAITING.name())
                .in(JobLogEntity::getTriggerStatus, JobTriggerStatus.PENDING.name(), JobTriggerStatus.DISPATCHING.name())
                .set(JobLogEntity::getTriggerStatus, JobTriggerStatus.DISPATCHING.name())
                .set(entry.getHandleStartTime() != null, JobLogEntity::getHandleStartTime, entry.getHandleStartTime())
                .set(JobLogEntity::getShardIndex, entry.getShardIndex())
                .set(JobLogEntity::getShardTotal, entry.getShardTotal())
                .set(JobLogEntity::getExecutorAddress, address)) > 0;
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
     *
     * @param logEntity       执行日志实体
     * @param executorAddress 目标执行器地址
     * @param msg             待确认原因说明
     * @return 仅首次标记为待确认时发送告警
     */
    private boolean updateTriggerUnknown(JobLogEntity logEntity, String executorAddress, String msg) {
        logEntity.setExecutorAddress(executorAddress);
        logEntity.setTriggerStatus(JobTriggerStatus.UNKNOWN.name());
        logEntity.setTriggerMsg(msg);
        int changed = jobLogMapper.update(unknownReceipt(logEntity)
                .eq(JobLogEntity::getHandleStatus, JobHandleStatus.WAITING.name()));
        if (changed == 0) {
            // 终止或超时先提交时仅补记投递信息，不再触发告警。
            jobLogMapper.update(unknownReceipt(logEntity)
                    .in(JobLogEntity::getHandleStatus, JobHandleStatus.KILLED.name(), JobHandleStatus.TIMEOUT.name()));
        }
        return changed > 0;
    }

    /**
     * 限定待确认回执的更新范围，保护已经由执行器确认的投递结果。
     *
     * @param entry 当前派发记录
     * @return 回执更新条件
     */
    private LambdaUpdateWrapper<JobLogEntity> unknownReceipt(JobLogEntity entry) {
        return new LambdaUpdateWrapper<JobLogEntity>()
                .eq(JobLogEntity::getId, entry.getId())
                .in(JobLogEntity::getTriggerStatus, JobTriggerStatus.PENDING.name(), JobTriggerStatus.DISPATCHING.name())
                .set(StringUtils.hasText(entry.getExecutorAddress()), JobLogEntity::getExecutorAddress, entry.getExecutorAddress())
                .set(JobLogEntity::getTriggerStatus, JobTriggerStatus.UNKNOWN.name())
                .set(JobLogEntity::getTriggerMsg, entry.getTriggerMsg());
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
     * @param job 任务配置
     * @param logEntity 日志实体
     * @param errorMsg  调度失败原因
     * @return 是否首次写入终态
     */
    private boolean updateTriggerFailure(JobInfoEntity job, JobLogEntity logEntity, String errorMsg) {
        OffsetDateTime now = OffsetDateTime.now();
        logEntity.setTriggerStatus(JobTriggerStatus.FAILED.name());
        logEntity.setTriggerMsg(errorMsg);
        logEntity.setHandleStatus(JobHandleStatus.FAILED.name());
        logEntity.setHandleMsg(errorMsg);
        logEntity.setHandleEndTime(now);
        logEntity.setDurationMs(0L);
        int attempt = logEntity.getRetryAttempt() == null ? 0 : logEntity.getRetryAttempt();
        if (job.getRetryCount() != null && attempt < job.getRetryCount()
                && jobLogMapper.retryUndelivered(logEntity, UuidV7Util.nextId(), Math.min(60L, 5L * (attempt + 1))) > 0) {
            return false;
        }
        return finishDispatch(logEntity);
    }

    /**
     * 仅当执行尚未结束时写入同步派发结果，保留巡检、终止或回调已提交的终态。
     *
     * @param result 调度及执行结果
     * @return 是否成功写入终态
     */
    private boolean finishDispatch(JobLogEntity result) {
        int updated = jobLogMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                .eq(JobLogEntity::getId, result.getId())
                .in(JobLogEntity::getHandleStatus, JobHandleStatus.WAITING.name(), JobHandleStatus.RUNNING.name())
                .set(JobLogEntity::getTriggerStatus, result.getTriggerStatus())
                .set(JobLogEntity::getTriggerMsg, result.getTriggerMsg())
                .set(JobLogEntity::getHandleStatus, result.getHandleStatus())
                .set(JobLogEntity::getHandleMsg, result.getHandleMsg())
                .set(result.getHandleStartTime() != null, JobLogEntity::getHandleStartTime, result.getHandleStartTime())
                .set(JobLogEntity::getHandleEndTime, result.getHandleEndTime())
                .set(JobLogEntity::getDurationMs, result.getDurationMs()));
        if (updated == 0) {
            // 人工终止或超时已经写入执行终态，仍需补齐独立的投递回执，避免滞留误报。
            jobLogMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                    .eq(JobLogEntity::getId, result.getId())
                    .in(JobLogEntity::getTriggerStatus, JobTriggerStatus.PENDING.name(),
                            JobTriggerStatus.DISPATCHING.name(), JobTriggerStatus.UNKNOWN.name())
                    .set(JobLogEntity::getTriggerStatus, result.getTriggerStatus())
                    .set(JobLogEntity::getTriggerMsg, result.getTriggerMsg()));
        }
        return updated > 0;
    }

    /**
     * 通过内部 HTTP 接口向目标执行器发送任务运行请求并校验响应码。
     *
     * @param baseUrl   执行器基础地址
     * @param cmd       调度请求上下文
     * @param logEntity 执行日志实体
     * @param shard     分片参数
     * @return 执行器受理回执消息
     */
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
                job.getTenantId(),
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

    /**
     * 分派 HTTP 回调模式任务，以 POST JSON 方式直连目标 URL 并同步记录执行耗时与响应结果。
     *
     * @param cmd 调度请求上下文
     * @return 执行日志 ID
     */
    private UUID dispatchHttpJob(DispatchCommand cmd) {
        JobInfoEntity job = cmd.job();
        String param = cmd.overrideParam();
        JobLogEntity logEntity = resolveOrInsertLog(cmd, ShardSpec.SINGLE, job.getHandlerName(), true);
        // 同步请求没有执行器开始回调，派发时一并持久化，供终止和超时巡检使用。
        logEntity.setHandleStartTime(OffsetDateTime.now());
        if (!prepareDelivery(logEntity, job.getHandlerName())) {
            return logEntity.getId();
        }

        Integer timeout = logEntity.getTimeoutSeconds();
        Duration budget = Duration.ofSeconds(timeout != null && timeout > 0 ? timeout : 60);
        long started = System.nanoTime();
        try {
            // 读取超时覆盖完整响应流，持续返回小块数据不能续期。
            var factory = new JdkClientHttpRequestFactory(taskClient);
            factory.enableCompression(false);
            factory.setReadTimeout(budget);
            String responseBody = directRestClient.mutate().requestFactory(factory).build().post()
                    .uri(URI.create(job.getHandlerName()))
                    .header("X-Trace-Id", logEntity.getTraceId())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(StringUtils.hasText(param) ? param : "{}")
                    .exchange((request, response) -> readHttpResult(response));
            if (System.nanoTime() - started >= budget.toNanos()) {
                throw new HttpTimeoutException("HTTP 任务已超过执行时限");
            }
            OffsetDateTime end = OffsetDateTime.now();
            logEntity.setTriggerStatus(JobTriggerStatus.SUCCESS.name());
            logEntity.setTriggerMsg("HTTP POST 调度成功");
            logEntity.setHandleStatus(JobHandleStatus.SUCCESS.name());
            logEntity.setHandleEndTime(end);
            logEntity.setDurationMs(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            logEntity.setHandleMsg(responseBody);
        } catch (Exception ex) {
            OffsetDateTime end = OffsetDateTime.now();
            String err = ex instanceof RestClientResponseException response
                    ? "HTTP 任务调用失败：" + response.getStatusCode().value() : "HTTP 任务调用失败，请检查目标可用性";
            log.warn("HTTP 任务派发失败: jobCode={}, logId={}, reason={}", job.getJobCode(), logEntity.getId(), ex.getClass().getSimpleName());
            // 仅在确定连接未建立时重试，避免重复执行已到达目标的请求。
            Throwable cause = NestedExceptionUtils.getMostSpecificCause(ex);
            boolean timedOut = cause instanceof SocketTimeoutException || cause instanceof HttpTimeoutException
                    || System.nanoTime() - started >= budget.toNanos();
            if (!timedOut && isDefinitelyNotDelivered(ex)) {
                if (updateTriggerFailure(job, logEntity, err)) {
                    alarmService.sendFailureAlarm(job, logEntity, err);
                }
                return logEntity.getId();
            }
            if (timedOut) {
                err = "HTTP 任务响应超时，执行结果待确认";
            }
            logEntity.setTriggerStatus(timedOut ? JobTriggerStatus.UNKNOWN.name() : JobTriggerStatus.FAILED.name());
            logEntity.setTriggerMsg(err);
            logEntity.setHandleStatus(timedOut ? JobHandleStatus.TIMEOUT.name() : JobHandleStatus.FAILED.name());
            logEntity.setHandleEndTime(end);
            logEntity.setDurationMs(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            logEntity.setHandleMsg(err);
        }
        // 持久化异常不能被当作 HTTP 调用失败再次写入。
        if (finishDispatch(logEntity) && !JobHandleStatus.SUCCESS.name().equals(logEntity.getHandleStatus())) {
            alarmService.sendFailureAlarm(job, logEntity, logEntity.getHandleMsg());
        }
        return logEntity.getId();
    }

    /**
     * 初始化一条待派发状态的定时任务执行日志实体。
     *
     * @param cmd   调度请求上下文
     * @param shard 分片参数
     * @return 新建执行日志实体
     */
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
        entity.setScheduleVersion(job.getScheduleVersion());
        entity.setTimeoutSeconds(job.getTimeoutSeconds());
        entity.setTriggerTime(OffsetDateTime.now());
        entity.setTriggerStatus(JobTriggerStatus.PENDING.name());
        entity.setHandleStatus(JobHandleStatus.WAITING.name());
        return entity;
    }

    /**
     * 按单节点路由策略（首个、随机或轮询）从候选健康实例中选取目标执行节点。
     *
     * @param jobId     任务 ID（用于维护独立轮询计数器）
     * @param instances 候选健康服务实例列表
     * @param strategy  路由策略枚举
     * @return 选中的目标服务实例
     */
    private ServiceInstance selectSingleInstance(UUID jobId, List<ServiceInstance> instances, JobRouteStrategy strategy) {
        if (instances.size() == 1 || strategy == JobRouteStrategy.FIRST) {
            return instances.get(0);
        }
        if (strategy == JobRouteStrategy.RANDOM) {
            return instances.get(ThreadLocalRandom.current().nextInt(instances.size()));
        }
        int idx = Math.floorMod(
                roundRobinCounters.get(jobId).getAndIncrement(),
                instances.size()
        );
        return instances.get(idx);
    }

    /**
     * 解析路由策略字符串，为空或非法时默认回退为轮询（ROUND_ROBIN）。
     *
     * @param raw 原始路由策略字符串
     * @return 路由策略枚举
     */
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

    /**
     * 查询目标执行器实例暴露的 {@code @CudxJob} 处理器元信息清单。
     *
     * @param instances 已声明执行器能力的实例列表
     * @return 首个有效的处理器清单，查询全部失败时返回空列表
     */
    private List<JobHandlerMeta> fetchHandlers(List<ServiceInstance> instances) {
        for (ServiceInstance instance : instances) {
            try {
                R<List<JobHandlerMeta>> resp = directRestClient.get()
                        .uri(instance.getUri().toString() + "/api/v1/job-executor/handlers")
                        .header("X-Job-Token", executorProperties.getAccessToken())
                        .retrieve()
                        .body(R_HANDLERS_TYPE);
                // 空清单也是有效响应，仅查询失败时切换实例。
                if (resp != null && resp.code() == 0 && resp.data() != null) {
                    return resp.data();
                }
            } catch (Exception ex) {
                log.warn("拉取执行器处理器清单失败，实例编号={}", instance.getInstanceId(), ex);
            }
        }
        return Collections.emptyList();
    }

    /**
     * 按声明的字符集限量读取成功响应，避免大响应占满堆内存。
     *
     * @param response 目标响应
     * @return 可写入日志的响应摘要
     * @throws IOException 读取响应失败
     */
    private String readHttpResult(ClientHttpResponse response) throws IOException {
        var status = response.getStatusCode();
        if (!status.is2xxSuccessful()) {
            // 重定向不能证明目标已处理本次调用，错误正文也不应进入告警。
            throw new RestClientResponseException("HTTP " + status.value(), status, "", null, null, null);
        }
        MediaType type;
        try {
            type = response.getHeaders().getContentType();
        } catch (InvalidMediaTypeException ex) {
            // 响应正文仅用于日志，无法解码时保留目标已返回的成功状态。
            log.warn("HTTP 任务响应类型无效，仅记录状态码：{}", status.value());
            return "HTTP " + status.value();
        }
        var charset = type != null && type.getCharset() != null ? type.getCharset() : StandardCharsets.UTF_8;
        try (var reader = new BufferedReader(new InputStreamReader(response.getBody(), charset))) {
            StringBuilder result = new StringBuilder();
            for (int ch; (ch = reader.read()) != -1; ) {
                if (result.length() == HTTP_RESULT_LIMIT) {
                    return JobLogText.prefix(result, HTTP_RESULT_LIMIT) + "... [响应已截断]";
                }
                // 数据库文本字段无法保存空字符。
                result.append(ch == 0 ? '\uFFFD' : (char) ch);
            }
            return result.isEmpty() ? "HTTP " + status.value() : result.toString();
        }
    }

    /**
     * 独立配置每次请求的等待时长，避免并发任务相互修改超时设置。
     *
     * @param seconds 等待响应的秒数
     * @return 禁止跳转的请求工厂
     */
    private static SimpleClientHttpRequestFactory requestFactory(int seconds) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory() {
            /**
             * 执行器请求携带内部认证信息，只允许访问选中的目标。
             *
             * @param connection 当前连接
             * @param httpMethod 请求方法
             * @throws IOException 初始化连接失败
             */
            @Override
            protected void prepareConnection(HttpURLConnection connection, String httpMethod) throws IOException {
                super.prepareConnection(connection, httpMethod);
                connection.setInstanceFollowRedirects(false);
            }
        };
        factory.setConnectTimeout(Duration.ofSeconds(Math.min(5, seconds)));
        // 底层套接字的超时参数是有符号整型毫秒值。
        factory.setReadTimeout((int) Math.min(Integer.MAX_VALUE, Duration.ofSeconds(seconds).toMillis()));
        return factory;
    }
}
