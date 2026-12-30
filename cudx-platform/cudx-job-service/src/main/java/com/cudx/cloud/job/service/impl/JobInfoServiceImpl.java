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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * 定时任务定义管理业务实现。
 */
@Service
public class JobInfoServiceImpl implements JobInfoService {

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
                .eq(StringUtils.hasText(q.getServiceName()), JobInfoEntity::getServiceName, q.getServiceName())
                .eq(q.getStatus() != null, JobInfoEntity::getStatus, q.getStatus())
                .and(StringUtils.hasText(q.getKeyword()), w -> w
                        .like(JobInfoEntity::getJobName, q.getKeyword().trim())
                        .or().like(JobInfoEntity::getJobCode, q.getKeyword().trim())
                        .or().like(JobInfoEntity::getHandlerName, q.getKeyword().trim()))
                .orderByDesc(JobInfoEntity::getCreatedAt);
        applyJobDataScope(wrapper, user);

        Page<JobInfoEntity> page = jobInfoMapper.selectPage(new Page<>(current, size), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), current, size);
    }

    @Override
    public JobInfoEntity getById(UUID id) {
        String tenantId = currentTenant();
        JobInfoEntity entity = jobInfoMapper.selectOne(new LambdaQueryWrapper<JobInfoEntity>()
                .eq(JobInfoEntity::getTenantId, tenantId)
                .eq(JobInfoEntity::getId, id));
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
                ? timeCalculator.computeNext(entity.getScheduleType(), entity.getScheduleConf(), now)
                : null);
        entity.setDeleted(false);

        jobInfoMapper.insert(entity);
        if (entity.getStatus() != null && entity.getStatus() == JobStatusConstants.STATUS_RUNNING) {
            schedulerEngine.wakeUp();
        }
        return entity;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "编辑定时任务", snapshot = true)
    public JobInfoEntity update(UUID id, JobInfoSaveRequest request) {
        validateRequest(request);
        JobInfoEntity entity = getById(id);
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
                ? timeCalculator.computeNext(entity.getScheduleType(), entity.getScheduleConf(), now)
                : null);
        entity.setScheduleVersion((entity.getScheduleVersion() != null ? entity.getScheduleVersion() : 0) + 1);

        jobInfoMapper.updateById(entity);
        if (entity.getNextTriggerTime() == null) {
            jobInfoMapper.update(new LambdaUpdateWrapper<JobInfoEntity>()
                    .eq(JobInfoEntity::getId, id)
                    .set(JobInfoEntity::getNextTriggerTime, null));
        } else {
            schedulerEngine.wakeUp();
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
        JobInfoEntity entity = getById(id);
        OffsetDateTime now = OffsetDateTime.now();
        OffsetDateTime next = timeCalculator.computeNext(entity.getScheduleType(), entity.getScheduleConf(), now);
        if (next == null) {
            // 当前调度配置不存在未来可触发时间，无法启动
            throw BusinessException.of(JobErrorCode.NO_FUTURE_TRIGGER_TIME);
        }
        String operator = currentUsername();
        entity.setStatus(JobStatusConstants.STATUS_RUNNING);
        entity.setNextTriggerTime(next);
        entity.setUpdatedBy(operator);
        entity.setUpdatedAt(now);
        jobInfoMapper.update(new LambdaUpdateWrapper<JobInfoEntity>()
                .eq(JobInfoEntity::getId, id)
                .set(JobInfoEntity::getStatus, JobStatusConstants.STATUS_RUNNING)
                .set(JobInfoEntity::getNextTriggerTime, next)
                .set(JobInfoEntity::getUpdatedBy, operator)
                .set(JobInfoEntity::getUpdatedAt, now));
        schedulerEngine.wakeUp();
        return entity;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("暂停定时任务")
    public JobInfoEntity stop(UUID id) {
        JobInfoEntity entity = getById(id);
        OffsetDateTime now = OffsetDateTime.now();
        String operator = currentUsername();
        entity.setStatus(JobStatusConstants.STATUS_STOPPED);
        entity.setNextTriggerTime(null);
        entity.setUpdatedBy(operator);
        entity.setUpdatedAt(now);
        jobInfoMapper.update(new LambdaUpdateWrapper<JobInfoEntity>()
                .eq(JobInfoEntity::getId, id)
                .set(JobInfoEntity::getStatus, JobStatusConstants.STATUS_STOPPED)
                .set(JobInfoEntity::getNextTriggerTime, null)
                .setSql("schedule_version = COALESCE(schedule_version, 0) + 1")
                .set(JobInfoEntity::getUpdatedBy, operator)
                .set(JobInfoEntity::getUpdatedAt, now));
        // 本机预读计划撤回延迟至事务提交后执行，避免事务回滚误取消正在运行的调度计划
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    schedulerEngine.cancelPlanned(id);
                }
            });
        } else {
            schedulerEngine.cancelPlanned(id);
        }
        return entity;
    }

    @Override
    public UUID triggerOnce(UUID id, String overrideParam) {
        JobInfoEntity entity = getById(id);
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
        UUID activeOrg = user.activeOrgUuid();
        if (user.effectiveDataScope() == DataScopeType.SELF) {
            applyJobSelfFilter(wrapper, user, activeOrg);
            return;
        }
        Set<UUID> allowedOrgs = user.allowedOrgUuids();
        if (allowedOrgs.isEmpty()) {
            applyJobSelfFilter(wrapper, user, activeOrg);
            return;
        }
        if (activeOrg != null && !allowedOrgs.contains(activeOrg)) {
            UUID userUuid = parseUuid(user.userId());
            wrapper.and(w -> w.in(JobInfoEntity::getOrgId, allowedOrgs)
                    .or(own -> {
                        own.eq(JobInfoEntity::getOrgId, activeOrg);
                        own.and(c -> {
                            boolean added = false;
                            if (userUuid != null) {
                                c.eq(JobInfoEntity::getOwnerUserId, userUuid);
                                added = true;
                            }
                            if (StringUtils.hasText(user.username())) {
                                if (added) {
                                    c.or();
                                }
                                c.eq(JobInfoEntity::getCreatedBy, user.username().trim());
                            }
                        });
                    }));
        } else {
            wrapper.in(JobInfoEntity::getOrgId, allowedOrgs);
        }
    }

    /**
     * 注入仅本人数据权限条件（匹配 ownerUserId 或 createdBy，并限定当前激活组织或空组织历史记录）。
     *
     * @param wrapper   查询条件包装器
     * @param user      当前用户上下文
     * @param activeOrg 当前激活组织 ID（可为空）
     */
    private void applyJobSelfFilter(LambdaQueryWrapper<JobInfoEntity> wrapper, UserContext user, UUID activeOrg) {
        UUID userUuid = parseUuid(user.userId());
        wrapper.and(w -> {
            boolean hasOwnerCondition = false;
            if (userUuid != null) {
                w.eq(JobInfoEntity::getOwnerUserId, userUuid);
                hasOwnerCondition = true;
            }
            if (StringUtils.hasText(user.username())) {
                if (hasOwnerCondition) {
                    w.or();
                }
                w.eq(JobInfoEntity::getCreatedBy, user.username().trim());
                hasOwnerCondition = true;
            }
            if (StringUtils.hasText(user.userId())) {
                if (hasOwnerCondition) {
                    w.or();
                }
                w.eq(JobInfoEntity::getCreatedBy, user.userId().trim());
            }
        });
        if (activeOrg != null) {
            wrapper.and(ow -> ow.eq(JobInfoEntity::getOrgId, activeOrg).or().isNull(JobInfoEntity::getOrgId));
        }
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
        String execType = StringUtils.hasText(request.getExecutorType())
                ? request.getExecutorType().trim().toUpperCase(Locale.ROOT)
                : JobExecutorType.BEAN.name();
        if (JobExecutorType.BEAN.name().equals(execType) && !StringUtils.hasText(request.getServiceName())) {
            // BEAN 模式下目标微服务名称不能为空
            throw BusinessException.of(JobErrorCode.BEAN_SERVICE_NAME_REQUIRED);
        }
        if (JobExecutorType.HTTP.name().equals(execType)
                && (!StringUtils.hasText(request.getHandlerName())
                || !(request.getHandlerName().startsWith("http://") || request.getHandlerName().startsWith("https://")))) {
            // HTTP 模式下处理器必须填写以 http:// 或 https:// 开头的目标 URL
            throw BusinessException.of(JobErrorCode.HTTP_HANDLER_URL_INVALID);
        }
        timeCalculator.validate(request.getScheduleType(), request.getScheduleConf());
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
        entity.setServiceName(StringUtils.hasText(req.getServiceName()) ? req.getServiceName().trim() : null);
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
        entity.setTimeoutSeconds(req.getTimeoutSeconds() != null && req.getTimeoutSeconds() > 0 ? req.getTimeoutSeconds() : 60);
        entity.setRetryCount(req.getRetryCount() != null && req.getRetryCount() >= 0 ? req.getRetryCount() : 0);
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
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
