package com.cudx.cloud.job.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.api.job.enums.JobBlockStrategy;
import com.cudx.cloud.api.job.enums.JobTriggerType;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.exception.CommonErrorCode;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.job.constant.JobStatusConstants;
import com.cudx.cloud.job.dto.ExecutorServiceVO;
import com.cudx.cloud.job.dto.JobInfoQuery;
import com.cudx.cloud.job.dto.JobInfoSaveRequest;
import com.cudx.cloud.job.entity.JobInfoEntity;
import com.cudx.cloud.job.enums.JobErrorCode;
import com.cudx.cloud.job.enums.JobExecutorType;
import com.cudx.cloud.job.enums.JobMisfireStrategy;
import com.cudx.cloud.job.enums.JobRouteStrategy;
import com.cudx.cloud.job.enums.JobScheduleType;
import com.cudx.cloud.job.mapper.JobInfoMapper;
import com.cudx.cloud.job.scheduler.JobDispatcher;
import com.cudx.cloud.job.scheduler.JobSchedulerEngine;
import com.cudx.cloud.job.scheduler.ScheduleTimeCalculator;
import com.cudx.cloud.job.service.JobInfoService;
import com.cudx.cloud.job.service.JobLogService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.ObjectUtils;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * 定时任务定义管理业务实现。
 */
@lombok.extern.slf4j.Slf4j
@Service
public class JobInfoServiceImpl implements JobInfoService {

    // 任务定义表的文本列长度，按 Unicode 码点计数。
    private static final int MAX_JOB_CODE_LENGTH = 100;
    private static final int MAX_JOB_NAME_LENGTH = 128;
    private static final int MAX_JOB_GROUP_LENGTH = 64;
    private static final int MAX_SERVICE_NAME_LENGTH = 100;
    private static final int MAX_HANDLER_NAME_LENGTH = 256;
    private static final int MAX_SCHEDULE_CONF_LENGTH = 128;
    private static final int MAX_REMARK_LENGTH = 500;

    /** 执行日志地址字段的字符上限。 */
    private static final int MAX_EXECUTOR_ADDRESS_LENGTH = 255;
    /** 网络端口上限。 */
    private static final int MAX_PORT = 65535;
    /** 任务允许的最短超时时间（秒）。 */
    private static final int MIN_TIMEOUT_SECONDS = 5;
    /** 任务允许的最长超时时间（秒）。 */
    private static final int MAX_TIMEOUT_SECONDS = 86400;
    /** 单次执行失败后的最大重试次数。 */
    private static final int MAX_RETRY_COUNT = 10;

    private final JobInfoMapper jobInfoMapper;
    private final ScheduleTimeCalculator timeCalculator;
    private final JobDispatcher dispatcher;
    private final JobSchedulerEngine schedulerEngine;

    /**
     * 构造定时任务管理服务。
     *
     * @param jobInfoMapper   任务定义 Mapper
     * @param timeCalculator  触发时间计算器
     * @param dispatcher      任务分发器
     * @param schedulerEngine 分布式调度引擎
     */
    public JobInfoServiceImpl(
            JobInfoMapper jobInfoMapper,
            ScheduleTimeCalculator timeCalculator,
            JobDispatcher dispatcher,
            JobSchedulerEngine schedulerEngine
    ) {
        this.jobInfoMapper = jobInfoMapper;
        this.timeCalculator = timeCalculator;
        this.dispatcher = dispatcher;
        this.schedulerEngine = schedulerEngine;
    }

    @Override
    public PageResult<JobInfoEntity> page(JobInfoQuery query) {
        UserContext user = UserContextHolder.get();
        JobInfoQuery q = query != null ? query : new JobInfoQuery();
        long current = Math.max(1L, q.getPage());
        long size = Math.min(100L, Math.max(1L, q.getSize()));
        if (user == null || !user.isAuthenticated()) {
            return PageResult.empty(current, size);
        }

        LambdaQueryWrapper<JobInfoEntity> wrapper = new LambdaQueryWrapper<JobInfoEntity>()
                .eq(JobInfoEntity::getTenantId, currentTenant())
                .eq(StringUtils.hasText(q.getJobGroup()), JobInfoEntity::getJobGroup, q.getJobGroup())
                // 历史 HTTP 任务可能残留服务名，按服务筛选时只匹配 BEAN 任务。
                .eq(StringUtils.hasText(q.getServiceName()), JobInfoEntity::getExecutorType, JobExecutorType.BEAN.name())
                .eq(StringUtils.hasText(q.getServiceName()), JobInfoEntity::getServiceName, q.getServiceName())
                .eq(q.getStatus() != null, JobInfoEntity::getStatus, q.getStatus())
                .and(StringUtils.hasText(q.getKeyword()), w -> w
                        .like(JobInfoEntity::getJobName, q.getKeyword().trim())
                        .or().like(JobInfoEntity::getJobCode, q.getKeyword().trim())
                        .or().like(JobInfoEntity::getHandlerName, q.getKeyword().trim()))
                .orderByDesc(JobInfoEntity::getCreatedAt)
                .orderByDesc(JobInfoEntity::getId);
        applyJobDataScope(wrapper, user);

        Page<JobInfoEntity> page = jobInfoMapper.selectPage(new Page<>(current, size), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), current, size);
    }

    @Override
    public JobInfoEntity getById(UUID id) {
        return loadJob(id, false);
    }

    /**
     * 修改任务前锁定当前租户的有效记录，避免并发启停和编辑使用旧版本。
     *
     * @param id 任务标识
     * @param lock 是否加行锁
     * @return 已完成数据权限检查的任务
     */
    private JobInfoEntity loadJob(UUID id, boolean lock) {
        String tenantId = currentTenant();
        JobInfoEntity entity = jobInfoMapper.selectOne(new LambdaQueryWrapper<JobInfoEntity>()
                .eq(JobInfoEntity::getTenantId, tenantId)
                .eq(JobInfoEntity::getId, id).last(lock, "FOR UPDATE"));
        if (entity == null) {
            // 定时任务不存在
            throw BusinessException.of(JobErrorCode.JOB_NOT_FOUND);
        }
        DataScopeValidator.assertCanAccess(entity.getOrgId(), resolveCreatorIdentifier(entity));
        return entity;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("新增定时任务")
    public JobInfoEntity create(JobInfoSaveRequest request) {
        validateRequest(request);
        String tenantId = currentTenant();
        String code = request.getJobCode().trim();
        long exists = jobInfoMapper.selectCount(new LambdaQueryWrapper<JobInfoEntity>()
                .eq(JobInfoEntity::getTenantId, tenantId)
                .eq(JobInfoEntity::getJobCode, code));
        if (exists > 0) {
            // 任务编码已存在：{0}
            throw BusinessException.of(JobErrorCode.JOB_CODE_ALREADY_EXISTS, code);
        }

        OffsetDateTime now = OffsetDateTime.now();
        UserContext user = UserContextHolder.get();

        JobInfoEntity entity = new JobInfoEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(tenantId);
        entity.setOrgId(DataScopeValidator.resolveWritableOrgId(null));
        entity.setOwnerUserId(parseUuid(user != null ? user.userId() : null));
        applyFields(entity, request);
        entity.setStatus(request.getStatus() != null && request.getStatus() == JobStatusConstants.STATUS_RUNNING
                ? JobStatusConstants.STATUS_RUNNING : JobStatusConstants.STATUS_STOPPED);
        entity.setNextTriggerTime(entity.getStatus() == JobStatusConstants.STATUS_RUNNING
                ? requireNextTime(entity, now)
                : null);
        entity.setDeleted(false);

        try {
            jobInfoMapper.insert(entity);
        } catch (DuplicateKeyException ex) {
            // 任务编码已存在
            throw translateCodeConflict(ex, JobErrorCode.JOB_CODE_ALREADY_EXISTS, code);
        }
        if (entity.getStatus() != null && entity.getStatus() == JobStatusConstants.STATUS_RUNNING) {
            JobTransactionActions.afterCommit(schedulerEngine::wakeUp);
        }
        return entity;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "编辑定时任务", snapshot = true)
    public JobInfoEntity update(UUID id, JobInfoSaveRequest request) {
        validateRequest(request);
        JobInfoEntity entity = loadJob(id, true);
        String code = request.getJobCode().trim();
        if (!code.equals(entity.getJobCode())) {
            long exists = jobInfoMapper.selectCount(new LambdaQueryWrapper<JobInfoEntity>()
                    .eq(JobInfoEntity::getTenantId, entity.getTenantId())
                    .eq(JobInfoEntity::getJobCode, code)
                    .ne(JobInfoEntity::getId, id));
            if (exists > 0) {
                // 任务编码已被占用：{0}
                throw BusinessException.of(JobErrorCode.JOB_CODE_OCCUPIED, code);
            }
        }

        OffsetDateTime now = OffsetDateTime.now();
        applyFields(entity, request);
        if (request.getStatus() != null) {
            entity.setStatus(request.getStatus() == JobStatusConstants.STATUS_RUNNING
                    ? JobStatusConstants.STATUS_RUNNING : JobStatusConstants.STATUS_STOPPED);
        }
        entity.setNextTriggerTime(entity.getStatus() != null && entity.getStatus() == JobStatusConstants.STATUS_RUNNING
                ? requireNextTime(entity, now)
                : null);

        entity.setUpdatedBy(currentUsername());
        entity.setUpdatedAt(now);
        // 只写表单字段和本次计划，显式清除切换执行模式后不再使用的服务名。
        LambdaUpdateWrapper<JobInfoEntity> changes = scheduleUpdate(entity)
                .set(JobInfoEntity::getJobCode, entity.getJobCode())
                .set(JobInfoEntity::getJobName, entity.getJobName())
                .set(JobInfoEntity::getJobGroup, entity.getJobGroup())
                .set(JobInfoEntity::getExecutorType, entity.getExecutorType())
                .set(JobInfoEntity::getServiceName, entity.getServiceName())
                .set(JobInfoEntity::getHandlerName, entity.getHandlerName())
                .set(JobInfoEntity::getJobParam, entity.getJobParam())
                .set(JobInfoEntity::getScheduleType, entity.getScheduleType())
                .set(JobInfoEntity::getScheduleConf, entity.getScheduleConf())
                .set(JobInfoEntity::getRouteStrategy, entity.getRouteStrategy())
                .set(JobInfoEntity::getBlockStrategy, entity.getBlockStrategy())
                .set(JobInfoEntity::getMisfireStrategy, entity.getMisfireStrategy())
                .set(JobInfoEntity::getTimeoutSeconds, entity.getTimeoutSeconds())
                .set(JobInfoEntity::getRetryCount, entity.getRetryCount())
                .set(JobInfoEntity::getAlarmUserIds, entity.getAlarmUserIds())
                .set(JobInfoEntity::getRemark, entity.getRemark());
        try {
            jobInfoMapper.update(changes);
        } catch (DuplicateKeyException ex) {
            // 任务编码已被占用
            throw translateCodeConflict(ex, JobErrorCode.JOB_CODE_OCCUPIED, code);
        }
        if (entity.getNextTriggerTime() != null) {
            JobTransactionActions.afterCommit(schedulerEngine::wakeUp);
        }
        return entity;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "删除定时任务", snapshot = true)
    public void delete(UUID id) {
        getById(id);
        jobInfoMapper.deleteById(id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("启动定时任务")
    public JobInfoEntity start(UUID id) {
        JobInfoEntity entity = loadJob(id, true);
        checkCleanupAccess(entity.getHandlerName());
        // 行锁内识别重复启动，保留现有计划及已预读的版本。缺失计划时仍允许重新计算。
        if (entity.getStatus() != null && entity.getStatus() == JobStatusConstants.STATUS_RUNNING
                && entity.getNextTriggerTime() != null) {
            return entity;
        }
        OffsetDateTime now = OffsetDateTime.now();
        OffsetDateTime next = requireNextTime(entity, now);
        String operator = currentUsername();
        entity.setStatus(JobStatusConstants.STATUS_RUNNING);
        entity.setNextTriggerTime(next);
        entity.setUpdatedBy(operator);
        entity.setUpdatedAt(now);
        jobInfoMapper.update(scheduleUpdate(entity));
        JobTransactionActions.afterCommit(schedulerEngine::wakeUp);
        return entity;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("暂停定时任务")
    public JobInfoEntity stop(UUID id) {
        JobInfoEntity entity = loadJob(id, true);
        OffsetDateTime now = OffsetDateTime.now();
        String operator = currentUsername();
        entity.setStatus(JobStatusConstants.STATUS_STOPPED);
        entity.setNextTriggerTime(null);
        entity.setUpdatedBy(operator);
        entity.setUpdatedAt(now);
        jobInfoMapper.update(scheduleUpdate(entity));
        return entity;
    }

    @Override
    public UUID triggerOnce(UUID id, String overrideParam) {
        JobInfoEntity entity = getById(id);
        checkCleanupAccess(entity.getHandlerName());
        validateText("jobParam", overrideParam, null);
        UserContext user = UserContextHolder.get();
        UUID triggerUserId = parseUuid(user != null ? user.userId() : null);
        return dispatcher.dispatch(new JobDispatcher.DispatchCommand(entity, JobTriggerType.MANUAL, overrideParam, triggerUserId, 0));
    }

    @Override
    public List<OffsetDateTime> previewNextTimes(String scheduleType, String scheduleConf, int count) {
        return timeCalculator.previewNextTimes(scheduleType, scheduleConf, count);
    }

    @Override
    public List<ExecutorServiceVO> listExecutors() {
        return dispatcher.discoverExecutors();
    }

    /**
     * 对定时任务分页查询注入当前用户的数据权限过滤条件。
     *
     * @param wrapper 查询包装器
     * @param user    当前用户上下文
     */
    private void applyJobDataScope(LambdaQueryWrapper<JobInfoEntity> wrapper, UserContext user) {
        if (user.canAccessAllOrgs()) {
            return;
        }
        Set<UUID> allowed = user.effectiveDataScope() == DataScopeType.SELF
                ? Set.of() : user.allowedOrgUuids();
        // 与详情校验一致：授权组织内可见，此外仅允许当前组织或无组织的本人任务。
        wrapper.and(scope -> {
            if (!allowed.isEmpty()) {
                scope.in(JobInfoEntity::getOrgId, allowed).or();
            }
            scope.nested(own -> applyJobSelfFilter(own, user));
        });
    }

    /**
     * 按归属人限定本人数据，仅在没有归属人时匹配历史创建人。
     *
     * @param wrapper 查询条件包装器
     * @param user 当前用户上下文
     */
    private void applyJobSelfFilter(LambdaQueryWrapper<JobInfoEntity> wrapper, UserContext user) {
        UUID activeOrg = user.activeOrgUuid();
        UUID owner = parseUuid(user.userId());
        wrapper.and(org -> org.isNull(JobInfoEntity::getOrgId)
                .or(activeOrg != null).eq(activeOrg != null, JobInfoEntity::getOrgId, activeOrg));
        wrapper.and(identity -> {
            if (owner != null) {
                identity.eq(JobInfoEntity::getOwnerUserId, owner).or();
            }
            identity.nested(legacy -> legacy.isNull(JobInfoEntity::getOwnerUserId)
                    .and(creator -> {
                        creator.eq(JobInfoEntity::getCreatedBy, user.userId().trim());
                        if (StringUtils.hasText(user.username())) {
                            creator.or().eq(JobInfoEntity::getCreatedBy, user.username().trim());
                        }
                    }));
        });
    }

    /**
     * 提取定时任务创建人标识（优先返回 UUID 形式的 ownerUserId，其次回退 createdBy 用户名）。
     *
     * @param entity 定时任务实体
     * @return 创建人标识字符串
     */
    private String resolveCreatorIdentifier(JobInfoEntity entity) {
        if (entity.getOwnerUserId() != null) {
            return entity.getOwnerUserId().toString();
        }
        return entity.getCreatedBy();
    }

    /**
     * 校验新增或编辑定时任务请求体的必填项、执行器模式约束及调度表达式合法性。
     *
     * @param request 任务保存请求体
     */
    private void validateRequest(JobInfoSaveRequest request) {
        if (request == null) {
            // 请求参数不能为空
            throw BusinessException.of(JobErrorCode.REQUEST_PARAM_REQUIRED);
        }
        if (!StringUtils.hasText(request.getJobCode())) {
            // 任务编码不能为空
            throw BusinessException.of(JobErrorCode.JOB_CODE_REQUIRED);
        }
        if (!StringUtils.hasText(request.getJobName())) {
            // 任务名称不能为空
            throw BusinessException.of(JobErrorCode.JOB_NAME_REQUIRED);
        }
        if (!StringUtils.hasText(request.getHandlerName())) {
            // 处理器名称或目标 URL 不能为空
            throw BusinessException.of(JobErrorCode.JOB_HANDLER_REQUIRED);
        }
        validateText("jobCode", request.getJobCode(), MAX_JOB_CODE_LENGTH);
        validateText("jobName", request.getJobName(), MAX_JOB_NAME_LENGTH);
        validateText("jobGroup", request.getJobGroup(), MAX_JOB_GROUP_LENGTH);
        validateText("serviceName", request.getServiceName(), MAX_SERVICE_NAME_LENGTH);
        validateText("handlerName", request.getHandlerName(), MAX_HANDLER_NAME_LENGTH);
        checkCleanupAccess(request.getHandlerName());
        validateText("scheduleConf", request.getScheduleConf(), MAX_SCHEDULE_CONF_LENGTH);
        validateText("remark", request.getRemark(), MAX_REMARK_LENGTH);
        validateText("jobParam", request.getJobParam(), null);
        validateText("alarmUserIds", request.getAlarmUserIds(), null);
        validateOption(request.getExecutorType(), JobExecutorType.values(), JobErrorCode.EXECUTOR_TYPE_INVALID);
        validateOption(request.getRouteStrategy(), JobRouteStrategy.values(), JobErrorCode.ROUTE_STRATEGY_INVALID);
        validateOption(request.getBlockStrategy(), JobBlockStrategy.values(), JobErrorCode.BLOCK_STRATEGY_INVALID);
        validateOption(request.getMisfireStrategy(), JobMisfireStrategy.values(), JobErrorCode.MISFIRE_STRATEGY_INVALID);
        Integer timeout = request.getTimeoutSeconds();
        if (timeout != null && (timeout < MIN_TIMEOUT_SECONDS || timeout > MAX_TIMEOUT_SECONDS)) {
            // 执行超时时间必须在 5 至 86400 秒之间
            throw BusinessException.of(JobErrorCode.TIMEOUT_INVALID);
        }
        Integer retries = request.getRetryCount();
        if (retries != null && (retries < 0 || retries > MAX_RETRY_COUNT)) {
            // 失败重试次数必须在 0 至 10 次之间
            throw BusinessException.of(JobErrorCode.RETRY_COUNT_INVALID);
        }
        Integer status = request.getStatus();
        if (status != null && status != JobStatusConstants.STATUS_RUNNING && status != JobStatusConstants.STATUS_STOPPED) {
            // 任务启停状态无效
            throw BusinessException.of(JobErrorCode.STATUS_INVALID);
        }
        String execType = StringUtils.hasText(request.getExecutorType())
                ? request.getExecutorType().trim().toUpperCase(Locale.ROOT)
                : JobExecutorType.BEAN.name();
        if (JobExecutorType.BEAN.name().equals(execType) && !StringUtils.hasText(request.getServiceName())) {
            // BEAN 模式下目标微服务名称不能为空
            throw BusinessException.of(JobErrorCode.BEAN_SERVICE_NAME_REQUIRED);
        }
        if (JobExecutorType.HTTP.name().equals(execType)
                && !validHttpTarget(request.getHandlerName())) {
            // HTTP 模式下处理器必须填写以 http:// 或 https:// 开头的目标 URL
            throw BusinessException.of(JobErrorCode.HTTP_HANDLER_URL_INVALID);
        }
        timeCalculator.validate(request.getScheduleType(), request.getScheduleConf());
    }

    /**
     * 空白选项沿用默认值，拒绝派发时会被静默替换的未知策略。
     *
     * @param value 请求选项
     * @param options 允许的枚举值
     * @param error 对应字段的错误码
     */
    private void validateOption(String value, Enum<?>[] options, JobErrorCode error) {
        if (StringUtils.hasText(value) && !ObjectUtils.containsConstant(options, value.trim().toUpperCase(Locale.ROOT), true)) {
            // 执行器类型或调度策略无效
            throw BusinessException.of(error);
        }
    }

    /**
     * 将任务保存请求中的可配置字段归一化并拷贝到任务实体中。
     *
     * @param entity 目标任务实体
     * @param req    任务保存请求体
     */
    private void applyFields(JobInfoEntity entity, JobInfoSaveRequest req) {
        entity.setJobCode(req.getJobCode().trim());
        entity.setJobName(req.getJobName().trim());
        entity.setJobGroup(StringUtils.hasText(req.getJobGroup()) ? req.getJobGroup().trim() : "platform");
        entity.setExecutorType(StringUtils.hasText(req.getExecutorType())
                ? req.getExecutorType().trim().toUpperCase(Locale.ROOT) : JobExecutorType.BEAN.name());
        // HTTP 任务不使用执行服务，忽略切换类型时表单残留的服务名。
        entity.setServiceName(JobExecutorType.BEAN.name().equals(entity.getExecutorType())
                && StringUtils.hasText(req.getServiceName()) ? req.getServiceName().trim() : null);
        entity.setHandlerName(req.getHandlerName().trim());
        entity.setJobParam(req.getJobParam() != null ? req.getJobParam().trim() : "");
        entity.setScheduleType(StringUtils.hasText(req.getScheduleType())
                ? req.getScheduleType().trim().toUpperCase(Locale.ROOT) : JobScheduleType.CRON.name());
        entity.setScheduleConf(req.getScheduleConf().trim());
        entity.setRouteStrategy(StringUtils.hasText(req.getRouteStrategy())
                ? req.getRouteStrategy().trim().toUpperCase(Locale.ROOT) : JobRouteStrategy.ROUND_ROBIN.name());
        entity.setBlockStrategy(StringUtils.hasText(req.getBlockStrategy())
                ? req.getBlockStrategy().trim().toUpperCase(Locale.ROOT) : JobBlockStrategy.DISCARD_LATER.name());
        entity.setMisfireStrategy(StringUtils.hasText(req.getMisfireStrategy())
                ? req.getMisfireStrategy().trim().toUpperCase(Locale.ROOT) : JobMisfireStrategy.IGNORE.name());
        entity.setTimeoutSeconds(req.getTimeoutSeconds() != null ? req.getTimeoutSeconds() : 60);
        entity.setRetryCount(req.getRetryCount() != null ? req.getRetryCount() : 0);
        entity.setAlarmUserIds(req.getAlarmUserIds() != null ? req.getAlarmUserIds().trim() : "");
        entity.setRemark(req.getRemark() != null ? req.getRemark().trim() : "");
    }

    /**
     * 获取当前登录用户上下文中的租户标识，缺失时回退默认租户。
     *
     * @return 当前租户标识
     */
    private String currentTenant() {
        UserContext user = UserContextHolder.get();
        return user != null && StringUtils.hasText(user.tenantId()) ? user.tenantId() : TenantConstants.DEFAULT_TENANT;
    }

    /**
     * 获取当前操作人标识（优先取 userId），缺失时回退为系统账号。
     *
     * @return 操作人标识
     */
    private String currentUsername() {
        UserContext user = UserContextHolder.get();
        return user != null && StringUtils.hasText(user.userId()) ? user.userId().trim() : "system";
    }

    /**
     * 安全解析 UUID 字符串，为空或格式非法时返回 {@code null}。
     *
     * @param raw 原始 UUID 字符串
     * @return UUID 实例或 {@code null}
     */
    private UUID parseUuid(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            UUID id = UUID.fromString(raw.trim());
            // 拒绝被解析器自动补零的缩写，避免匹配到其他用户的归属标识。
            return id.toString().equalsIgnoreCase(raw.trim()) ? id : null;
        } catch (IllegalArgumentException ex) {
            log.debug("当前用户标识不是有效的 UUID，跳过归属标识匹配");
            return null;
        }
    }

    /**
     * 构建调度计划变更，仅写当前租户的调度字段。
     *
     * @param entity 锁定后生成的新计划
     * @return 局部更新条件
     */
    private LambdaUpdateWrapper<JobInfoEntity> scheduleUpdate(JobInfoEntity entity) {
        entity.setScheduleVersion((entity.getScheduleVersion() != null ? entity.getScheduleVersion() : 0) + 1);
        return new LambdaUpdateWrapper<JobInfoEntity>()
                .eq(JobInfoEntity::getId, entity.getId())
                .eq(JobInfoEntity::getTenantId, entity.getTenantId())
                .set(JobInfoEntity::getStatus, entity.getStatus())
                .set(JobInfoEntity::getNextTriggerTime, entity.getNextTriggerTime())
                .set(JobInfoEntity::getScheduleVersion, entity.getScheduleVersion())
                .set(JobInfoEntity::getUpdatedAt, entity.getUpdatedAt())
                .set(JobInfoEntity::getUpdatedBy, entity.getUpdatedBy());
    }

    /**
     * 校验运行中的任务存在下一次触发时间。
     *
     * @param entity 任务配置
     * @param now 计算基准
     * @return 下一次触发时间
     */
    private OffsetDateTime requireNextTime(JobInfoEntity entity, OffsetDateTime now) {
        OffsetDateTime next = timeCalculator.computeNext(entity.getScheduleType(), entity.getScheduleConf(), now);
        if (next == null) {
            // 任务没有未来可用的触发时间
            throw BusinessException.of(JobErrorCode.NO_FUTURE_TRIGGER_TIME);
        }
        return next;
    }

    /**
     * 校验完整请求地址，避免无效目标在执行或写入调度日志时才失败。
     *
     * @param handler 任务目标地址
     * @return 地址是否可用
     */
    private boolean validHttpTarget(String handler) {
        if (!StringUtils.hasText(handler)) {
            return false;
        }
        String target = handler.trim();
        if (target.codePointCount(0, target.length()) > MAX_EXECUTOR_ADDRESS_LENGTH) {
            return false;
        }
        try {
            URI uri = new URI(target);
            return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && uri.getPort() != 0 && uri.getPort() <= MAX_PORT;
        } catch (URISyntaxException ex) {
            log.debug("任务目标地址格式错误，错误位置为 {}", ex.getIndex());
            return false;
        }
    }

    /**
     * 在持久化前校验文本，长度以实际保存的去首尾空格后的值为准。
     *
     * @param field 请求字段名
     * @param value 原始文本
     * @param limit 字符数上限，长文本列为空
     */
    private void validateText(String field, String value, Integer limit) {
        if (value == null) {
            return;
        }
        if (value.indexOf('\0') >= 0) {
            // 字段不能包含空字符
            throw BusinessException.of(JobErrorCode.TEXT_CONTAINS_NUL, field);
        }
        String trimmed = value.trim();
        if (limit != null && trimmed.codePointCount(0, trimmed.length()) > limit) {
            // 字段长度不能超过指定字符数
            throw BusinessException.of(JobErrorCode.TEXT_TOO_LONG, field, limit);
        }
    }

    /**
     * 预检查与写入之间仍可能发生并发抢占，仅转换任务编码唯一索引冲突。
     *
     * @param failure 写入异常
     * @param error 新增或编辑对应的业务错误
     * @param code 任务编码
     * @return 对应的业务异常或其他约束产生的原始异常
     */
    private RuntimeException translateCodeConflict(DuplicateKeyException failure, JobErrorCode error, String code) {
        String detail = failure.getMostSpecificCause().getMessage();
        if (detail == null || !detail.contains("\"uk_job_info_code\"")) {
            return failure;
        }
        log.debug("并发写入任务时编码已被占用", failure);
        // 任务编码已存在或已被占用
        return BusinessException.of(error, code);
    }

    /**
     * 内置清理处理器按执行记录的租户清理全部组织日志，配置与触发均需相应权限。
     *
     * @param handlerName 任务处理器名称
     */
    private void checkCleanupAccess(String handlerName) {
        if (handlerName == null || !JobLogService.CLEAN_HANDLER.equals(handlerName.trim())) {
            return;
        }
        UserContext user = UserContextHolder.requireUser();
        if (!user.canAccessAllOrgs() || !user.hasAnyPermission(JobLogService.CLEAN_PERMISSION)) {
            // 权限不足：当前账号缺少所需操作权限
            throw BusinessException.of(CommonErrorCode.AUTH_PERMISSION_DENIED);
        }
    }
}
