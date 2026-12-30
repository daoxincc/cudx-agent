package com.cudx.cloud.admin.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.admin.entity.AiTokenQuotaPolicyEntity;
import com.cudx.cloud.admin.entity.AiTokenUsageLedgerEntity;
import com.cudx.cloud.admin.entity.AiTokenUsageLogEntity;
import com.cudx.cloud.admin.mapper.AiTokenQuotaPolicyMapper;
import com.cudx.cloud.admin.mapper.AiTokenUsageLedgerMapper;
import com.cudx.cloud.admin.mapper.AiTokenUsageLogMapper;
import com.cudx.cloud.admin.service.TokenQuotaService;
import com.cudx.cloud.api.admin.dto.EffectiveTokenQuota;
import com.cudx.cloud.api.admin.dto.TokenUsageRecordRequest;
import com.cudx.cloud.api.admin.enums.AiUsageScene;
import com.cudx.cloud.api.admin.enums.QuotaExceedAction;
import com.cudx.cloud.api.admin.enums.QuotaScopeType;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.admin.enums.PlatformAdminErrorCode;
import com.cudx.cloud.admin.enums.QuotaPeriodType;
import com.cudx.cloud.admin.enums.UsageOwnerType;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.mybatis.datascope.DataScopeHelper;
import com.cudx.cloud.common.util.UuidV7Util;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * AI Token 配额策略、周期账本与逐笔消耗流水服务实现。
 */
@Slf4j
@Service
public class TokenQuotaServiceImpl implements TokenQuotaService {

    private static final String DEFAULT_TARGET_ID = "DEFAULT";
    private static final long UNLIMITED = -1L;
    private static final int DEFAULT_WARN_PCT = 80;
    private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DAILY_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter MONTHLY_FMT = DateTimeFormatter.ofPattern("yyyy-MM");

    private final AiTokenQuotaPolicyMapper policyMapper;
    private final AiTokenUsageLedgerMapper ledgerMapper;
    private final AiTokenUsageLogMapper logMapper;

    /**
     * 构造方法，注入配额规则、周期账本与消耗流水 Mapper。
     */
    public TokenQuotaServiceImpl(
            AiTokenQuotaPolicyMapper policyMapper,
            AiTokenUsageLedgerMapper ledgerMapper,
            AiTokenUsageLogMapper logMapper
    ) {
        this.policyMapper = policyMapper;
        this.ledgerMapper = ledgerMapper;
        this.logMapper = logMapper;
    }

    /**
     * 分页查询 Token 配额规则列表。
     */
    @Override
    public PageResult<AiTokenQuotaPolicyEntity> pagePolicies(String tenantId, QuotaPolicyQuery query) {
        String tid = normalizeTenant(tenantId);
        int pageNum = Math.max(1, query.pageNum());
        int pageSize = Math.min(Math.max(1, query.pageSize()), 100);
        LambdaQueryWrapper<AiTokenQuotaPolicyEntity> wrapper = new LambdaQueryWrapper<AiTokenQuotaPolicyEntity>()
                .eq(AiTokenQuotaPolicyEntity::getTenantId, tid)
                .eq(query.scopeType() != null, AiTokenQuotaPolicyEntity::getScopeType,
                        query.scopeType() != null ? query.scopeType().name() : null)
                .eq(hasText(query.status()), AiTokenQuotaPolicyEntity::getStatus, query.status())
                .orderByDesc(AiTokenQuotaPolicyEntity::getUpdatedAt);
        if (hasText(query.keyword())) {
            String kw = query.keyword().trim();
            wrapper.and(w -> w.like(AiTokenQuotaPolicyEntity::getTargetName, kw)
                    .or()
                    .like(AiTokenQuotaPolicyEntity::getTargetId, kw)
                    .or()
                    .like(AiTokenQuotaPolicyEntity::getRemark, kw));
        }
        Page<AiTokenQuotaPolicyEntity> page = policyMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), pageNum, pageSize);
    }

    /**
     * 新增 Token 配额规则。
     */
    @Override
    @DataChangeAudit(value = "新增 Token 配额规则", snapshot = true)
    @Transactional(rollbackFor = Exception.class)
    public AiTokenQuotaPolicyEntity createPolicy(String tenantId, String operator, QuotaPolicySaveRequest req) {
        validateSaveRequest(req);
        String tid = normalizeTenant(tenantId);
        String targetId = normalizeTargetId(req.scopeType(), req.targetId());

        Long existing = policyMapper.selectCount(new LambdaQueryWrapper<AiTokenQuotaPolicyEntity>()
                .eq(AiTokenQuotaPolicyEntity::getTenantId, tid)
                .eq(AiTokenQuotaPolicyEntity::getScopeType, req.scopeType().name())
                .eq(AiTokenQuotaPolicyEntity::getTargetId, targetId));
        if (existing != null && existing > 0) {
            // 该生效维度与目标已存在配额规则，请直接编辑
            throw BusinessException.of(PlatformAdminErrorCode.QUOTA_RULE_EXISTS);
        }

        OffsetDateTime now = OffsetDateTime.now();
        AiTokenQuotaPolicyEntity entity = new AiTokenQuotaPolicyEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(tid);
        entity.setScopeType(req.scopeType().name());
        entity.setTargetId(targetId);
        entity.setTargetName(resolveTargetName(req.scopeType(), targetId, req.targetName()));
        entity.setDailyTokenLimit(normalizeLimit(req.dailyTokenLimit()));
        entity.setMonthlyTokenLimit(normalizeLimit(req.monthlyTokenLimit()));
        entity.setMonthlyCostLimit(BigDecimal.valueOf(UNLIMITED));
        entity.setExceedAction((req.exceedAction() != null ? req.exceedAction() : defaultExceedAction(req.scopeType())).name());
        entity.setWarnThresholdPct(normalizeWarnPct(req.warnThresholdPct()));
        entity.setStatus(EnableStatus.DISABLED.name().equalsIgnoreCase(req.status())
                ? EnableStatus.DISABLED.name() : EnableStatus.ACTIVE.name());
        entity.setRemark(req.remark() != null ? req.remark().trim() : "");
        if (hasText(operator)) {
            entity.setCreatedBy(operator.trim());
        }
        policyMapper.insert(entity);
        return entity;
    }

    /**
     * 编辑既有 Token 配额规则。
     */
    @Override
    @DataChangeAudit(value = "编辑 Token 配额规则", snapshot = true)
    @Transactional(rollbackFor = Exception.class)
    public AiTokenQuotaPolicyEntity updatePolicy(String tenantId, UUID id, QuotaPolicySaveRequest req) {
        validateSaveRequest(req);
        String tid = normalizeTenant(tenantId);
        AiTokenQuotaPolicyEntity existing = policyMapper.selectOne(new LambdaQueryWrapper<AiTokenQuotaPolicyEntity>()
                .eq(AiTokenQuotaPolicyEntity::getTenantId, tid)
                .eq(AiTokenQuotaPolicyEntity::getId, id));
        if (existing == null) {
            // 配额规则不存在
            throw BusinessException.of(PlatformAdminErrorCode.QUOTA_RULE_NOT_FOUND);
        }
        String targetId = normalizeTargetId(req.scopeType(), req.targetId());
        Long dup = policyMapper.selectCount(new LambdaQueryWrapper<AiTokenQuotaPolicyEntity>()
                .eq(AiTokenQuotaPolicyEntity::getTenantId, tid)
                .eq(AiTokenQuotaPolicyEntity::getScopeType, req.scopeType().name())
                .eq(AiTokenQuotaPolicyEntity::getTargetId, targetId)
                .ne(AiTokenQuotaPolicyEntity::getId, id));
        if (dup != null && dup > 0) {
            // 目标配额规则已存在冲突，请检查维度与对象
            throw BusinessException.of(PlatformAdminErrorCode.QUOTA_RULE_CONFLICT);
        }

        OffsetDateTime now = OffsetDateTime.now();
        String targetName = resolveTargetName(req.scopeType(), targetId, req.targetName());
        long dailyLimit = normalizeLimit(req.dailyTokenLimit());
        long monthlyLimit = normalizeLimit(req.monthlyTokenLimit());
        String exceedAction = (req.exceedAction() != null ? req.exceedAction() : defaultExceedAction(req.scopeType())).name();
        int warnPct = normalizeWarnPct(req.warnThresholdPct());
        String status = EnableStatus.DISABLED.name().equalsIgnoreCase(req.status())
                ? EnableStatus.DISABLED.name() : EnableStatus.ACTIVE.name();
        String remark = req.remark() != null ? req.remark().trim() : "";

        policyMapper.update(new LambdaUpdateWrapper<AiTokenQuotaPolicyEntity>()
                .eq(AiTokenQuotaPolicyEntity::getTenantId, tid)
                .eq(AiTokenQuotaPolicyEntity::getId, id)
                .set(AiTokenQuotaPolicyEntity::getScopeType, req.scopeType().name())
                .set(AiTokenQuotaPolicyEntity::getTargetId, targetId)
                .set(AiTokenQuotaPolicyEntity::getTargetName, targetName)
                .set(AiTokenQuotaPolicyEntity::getDailyTokenLimit, dailyLimit)
                .set(AiTokenQuotaPolicyEntity::getMonthlyTokenLimit, monthlyLimit)
                .set(AiTokenQuotaPolicyEntity::getExceedAction, exceedAction)
                .set(AiTokenQuotaPolicyEntity::getWarnThresholdPct, warnPct)
                .set(AiTokenQuotaPolicyEntity::getStatus, status)
                .set(AiTokenQuotaPolicyEntity::getRemark, remark)
                .set(AiTokenQuotaPolicyEntity::getUpdatedAt, now));

        return policyMapper.selectById(id);
    }

    /**
     * 切换配额规则启停状态。
     */
    @Override
    @DataChangeAudit(value = "切换 Token 配额规则状态", snapshot = true)
    @Transactional(rollbackFor = Exception.class)
    public void togglePolicyStatus(String tenantId, UUID id, String status) {
        String tid = normalizeTenant(tenantId);
        String normalizedStatus = EnableStatus.DISABLED.name().equalsIgnoreCase(status)
                ? EnableStatus.DISABLED.name() : EnableStatus.ACTIVE.name();
        int updated = policyMapper.update(new LambdaUpdateWrapper<AiTokenQuotaPolicyEntity>()
                .eq(AiTokenQuotaPolicyEntity::getTenantId, tid)
                .eq(AiTokenQuotaPolicyEntity::getId, id)
                .set(AiTokenQuotaPolicyEntity::getStatus, normalizedStatus)
                .set(AiTokenQuotaPolicyEntity::getUpdatedAt, OffsetDateTime.now()));
        if (updated == 0) {
            // 配额规则不存在
            throw BusinessException.of(PlatformAdminErrorCode.QUOTA_RULE_NOT_FOUND);
        }
    }

    /**
     * 删除配额规则。
     */
    @Override
    @DataChangeAudit(value = "删除 Token 配额规则", snapshot = true)
    @Transactional(rollbackFor = Exception.class)
    public void deletePolicy(String tenantId, UUID id) {
        String tid = normalizeTenant(tenantId);
        int deleted = policyMapper.delete(new LambdaQueryWrapper<AiTokenQuotaPolicyEntity>()
                .eq(AiTokenQuotaPolicyEntity::getTenantId, tid)
                .eq(AiTokenQuotaPolicyEntity::getId, id));
        if (deleted == 0) {
            // 配额规则不存在
            throw BusinessException.of(PlatformAdminErrorCode.QUOTA_RULE_NOT_FOUND);
        }
    }

    /**
     * 分页查询周期用量账本。
     */
    @Override
    public PageResult<AiTokenUsageLedgerEntity> pageLedger(String tenantId, UsageLedgerQuery query) {
        String tid = normalizeTenant(tenantId);
        int pageNum = Math.max(1, query.pageNum());
        int pageSize = Math.min(Math.max(1, query.pageSize()), 100);
        String periodType = QuotaPeriodType.MONTHLY.name().equalsIgnoreCase(query.periodType())
                ? QuotaPeriodType.MONTHLY.name() : QuotaPeriodType.DAILY.name();
        String periodKey = hasText(query.periodKey())
                ? query.periodKey().trim()
                : currentPeriodKey(periodType);

        LambdaQueryWrapper<AiTokenUsageLedgerEntity> wrapper = new LambdaQueryWrapper<AiTokenUsageLedgerEntity>()
                .eq(AiTokenUsageLedgerEntity::getTenantId, tid)
                .eq(query.usageScene() != null, AiTokenUsageLedgerEntity::getUsageScene,
                        query.usageScene() != null ? query.usageScene().name() : null)
                .eq(AiTokenUsageLedgerEntity::getPeriodType, periodType)
                .eq(AiTokenUsageLedgerEntity::getPeriodKey, periodKey)
                .orderByDesc(AiTokenUsageLedgerEntity::getTotalTokens);
        if (hasText(query.keyword())) {
            String kw = query.keyword().trim();
            wrapper.and(w -> w.like(AiTokenUsageLedgerEntity::getOwnerName, kw)
                    .or()
                    .like(AiTokenUsageLedgerEntity::getOwnerId, kw));
        }
        Page<AiTokenUsageLedgerEntity> page = ledgerMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), pageNum, pageSize);
    }

    /**
     * 分页查询逐笔 Token 消耗流水，并返回当前筛选条件下的汇总统计。
     */
    @Override
    public UsageLogPageResult pageUsageLogs(String tenantId, UsageLogQuery query) {
        String tid = normalizeTenant(tenantId);
        int pageNum = Math.max(1, query.pageNum());
        int pageSize = Math.min(Math.max(1, query.pageSize()), 100);
        LambdaQueryWrapper<AiTokenUsageLogEntity> wrapper = buildUsageLogQuery(tid, query);
        Page<AiTokenUsageLogEntity> page = logMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);

        List<AiTokenUsageLogEntity> statRows = logMapper.selectList(
                buildUsageLogQuery(tid, query).select(
                        AiTokenUsageLogEntity::getPromptTokens,
                        AiTokenUsageLogEntity::getCompletionTokens,
                        AiTokenUsageLogEntity::getCachedTokens,
                        AiTokenUsageLogEntity::getTotalTokens,
                        AiTokenUsageLogEntity::getEstimatedCost
                )
        );
        long totalPrompt = 0L;
        long totalCompletion = 0L;
        long totalCached = 0L;
        long totalTokens = 0L;
        BigDecimal totalCost = BigDecimal.ZERO;
        for (AiTokenUsageLogEntity row : statRows) {
            totalPrompt += safeLong(row.getPromptTokens());
            totalCompletion += safeLong(row.getCompletionTokens());
            totalCached += safeLong(row.getCachedTokens());
            totalTokens += safeLong(row.getTotalTokens());
            if (row.getEstimatedCost() != null) {
                totalCost = totalCost.add(row.getEstimatedCost());
            }
        }
        UsageSummaryStats summary = new UsageSummaryStats(
                statRows.size(), totalPrompt, totalCompletion, totalCached, totalTokens, totalCost
        );
        return new UsageLogPageResult(
                PageResult.of(page.getRecords(), page.getTotal(), pageNum, pageSize),
                summary
        );
    }

    /**
     * 查询当前登录用户的个人对话额度概览。
     */
    @Override
    public MyQuotaOverview getMyQuota(String tenantId, String userId, UUID activeOrgId, List<String> roles) {
        EffectiveTokenQuota eff = resolveEffectiveChatQuota(tenantId, userId, activeOrgId, roles);
        return new MyQuotaOverview(
                eff.matchedScope(),
                eff.dailyTokenLimit(),
                eff.dailyUsedTokens(),
                eff.monthlyTokenLimit(),
                eff.monthlyUsedTokens(),
                eff.exceedAction()
        );
    }

    /**
     * 解析指定用户在个人对话场景下生效的配额策略（优先级：USER > ROLE > ORG > TENANT_DEFAULT）。
     * 管理员同样受规则约束，除非显式配置 -1。
     */
    @Override
    public EffectiveTokenQuota resolveEffectiveChatQuota(
            String tenantId,
            String userId,
            UUID activeOrgId,
            List<String> roles
    ) {
        String tid = normalizeTenant(tenantId);
        List<AiTokenQuotaPolicyEntity> activePolicies = policyMapper.selectList(
                new LambdaQueryWrapper<AiTokenQuotaPolicyEntity>()
                        .eq(AiTokenQuotaPolicyEntity::getTenantId, tid)
                        .eq(AiTokenQuotaPolicyEntity::getStatus, EnableStatus.ACTIVE.name())
                        .in(AiTokenQuotaPolicyEntity::getScopeType, List.of(
                                QuotaScopeType.USER.name(),
                                QuotaScopeType.ROLE.name(),
                                QuotaScopeType.ORG.name(),
                                QuotaScopeType.TENANT_DEFAULT.name()))
        );

        long dailyUsed = loadLedgerTokens(tid, AiUsageScene.CHAT.name(),
                UsageOwnerType.USER.name(), userId, QuotaPeriodType.DAILY.name());
        long monthlyUsed = loadLedgerTokens(tid, AiUsageScene.CHAT.name(),
                UsageOwnerType.USER.name(), userId, QuotaPeriodType.MONTHLY.name());

        if (activePolicies.isEmpty()) {
            return new EffectiveTokenQuota(null, UNLIMITED, UNLIMITED, QuotaExceedAction.BLOCK, DEFAULT_WARN_PCT, dailyUsed, monthlyUsed);
        }

        // 1. 个人专属配额（最高优先级）
        if (hasText(userId)) {
            for (AiTokenQuotaPolicyEntity p : activePolicies) {
                if (QuotaScopeType.USER.name().equals(p.getScopeType()) && userId.equals(p.getTargetId())) {
                    return toEffective(QuotaScopeType.USER, p, dailyUsed, monthlyUsed);
                }
            }
        }

        // 2. 角色配额（命中多个角色时取最宽松额度）
        if (roles != null && !roles.isEmpty()) {
            List<String> upperRoles = roles.stream()
                    .filter(TokenQuotaServiceImpl::hasText)
                    .map(r -> r.trim().toUpperCase(Locale.ROOT))
                    .toList();
            List<AiTokenQuotaPolicyEntity> matchedRoles = activePolicies.stream()
                    .filter(p -> QuotaScopeType.ROLE.name().equals(p.getScopeType())
                            && upperRoles.contains(p.getTargetId().toUpperCase(Locale.ROOT)))
                    .toList();
            if (!matchedRoles.isEmpty()) {
                return mergeRelaxedRolePolicies(matchedRoles, dailyUsed, monthlyUsed);
            }
        }

        // 3. 组织级默认配额
        if (activeOrgId != null) {
            String orgKey = activeOrgId.toString();
            for (AiTokenQuotaPolicyEntity p : activePolicies) {
                if (QuotaScopeType.ORG.name().equals(p.getScopeType()) && orgKey.equals(p.getTargetId())) {
                    return toEffective(QuotaScopeType.ORG, p, dailyUsed, monthlyUsed);
                }
            }
        }

        // 4. 租户默认兜底配额
        for (AiTokenQuotaPolicyEntity p : activePolicies) {
            if (QuotaScopeType.TENANT_DEFAULT.name().equals(p.getScopeType())) {
                return toEffective(QuotaScopeType.TENANT_DEFAULT, p, dailyUsed, monthlyUsed);
            }
        }

        return new EffectiveTokenQuota(null, UNLIMITED, UNLIMITED, QuotaExceedAction.BLOCK, DEFAULT_WARN_PCT, dailyUsed, monthlyUsed);
    }

    /**
     * 解析工作流 AI 节点在成本归属组织下生效的业务池配额策略（WORKFLOW_ORG > 默认放行）。
     */
    @Override
    public EffectiveTokenQuota resolveEffectiveWorkflowQuota(String tenantId, UUID costOrgId) {
        String tid = normalizeTenant(tenantId);
        String ownerId = costOrgId != null ? costOrgId.toString() : DEFAULT_TARGET_ID;
        long dailyUsed = loadLedgerTokens(tid, AiUsageScene.WORKFLOW.name(),
                UsageOwnerType.ORG.name(), ownerId, QuotaPeriodType.DAILY.name());
        long monthlyUsed = loadLedgerTokens(tid, AiUsageScene.WORKFLOW.name(),
                UsageOwnerType.ORG.name(), ownerId, QuotaPeriodType.MONTHLY.name());

        if (costOrgId != null) {
            AiTokenQuotaPolicyEntity orgPolicy = policyMapper.selectOne(
                    new LambdaQueryWrapper<AiTokenQuotaPolicyEntity>()
                            .eq(AiTokenQuotaPolicyEntity::getTenantId, tid)
                            .eq(AiTokenQuotaPolicyEntity::getScopeType, QuotaScopeType.WORKFLOW_ORG.name())
                            .eq(AiTokenQuotaPolicyEntity::getTargetId, costOrgId.toString())
                            .eq(AiTokenQuotaPolicyEntity::getStatus, EnableStatus.ACTIVE.name())
            );
            if (orgPolicy != null) {
                return toEffective(QuotaScopeType.WORKFLOW_ORG, orgPolicy, dailyUsed, monthlyUsed);
            }
        }
        return new EffectiveTokenQuota(null, UNLIMITED, UNLIMITED, QuotaExceedAction.WARN, DEFAULT_WARN_PCT, dailyUsed, monthlyUsed);
    }

    /**
     * 落库逐笔 Token 消耗明细流水并原子累加日/月账本（口径：promptTokens + completionTokens）。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void recordUsage(TokenUsageRecordRequest req) {
        if (req == null) {
            return;
        }
        String tid = normalizeTenant(req.tenantId());
        AiUsageScene scene = req.usageScene() != null ? req.usageScene() : AiUsageScene.CHAT;
        long promptTokens = Math.max(0L, req.promptTokens());
        long completionTokens = Math.max(0L, req.completionTokens());
        long cachedTokens = Math.max(0L, req.cachedTokens());
        long totalTokens = req.totalTokens() > 0 ? req.totalTokens() : (promptTokens + completionTokens);
        BigDecimal cost = req.estimatedCost() != null ? req.estimatedCost() : BigDecimal.ZERO;

        AiTokenUsageLogEntity logEntity = new AiTokenUsageLogEntity();
        logEntity.setId(UuidV7Util.nextId());
        logEntity.setTenantId(tid);
        logEntity.setUsageScene(scene.name());
        logEntity.setCostOrgId(req.costOrgId());
        logEntity.setCostOrgName(safeStr(req.costOrgName()));
        logEntity.setUserId(safeStr(req.userId()));
        logEntity.setUsername(safeStr(req.username()));
        logEntity.setBizType(safeStr(req.bizType()));
        logEntity.setBizId(safeStr(req.bizId()));
        logEntity.setBizName(truncate(safeStr(req.bizName()), 256));
        logEntity.setRunId(safeStr(req.runId()));
        logEntity.setTraceId(safeStr(req.traceId()));
        logEntity.setModelDefinitionId(req.modelDefinitionId());
        logEntity.setModelName(safeStr(req.modelName()));
        logEntity.setProviderType(safeStr(req.providerType()));
        logEntity.setPromptTokens(promptTokens);
        logEntity.setCompletionTokens(completionTokens);
        logEntity.setCachedTokens(cachedTokens);
        logEntity.setTotalTokens(totalTokens);
        logEntity.setEstimatedCost(cost);
        logEntity.setLatencyMs(Math.max(0L, req.latencyMs()));
        logMapper.insert(logEntity);

        // 按业务场景路由账本归属主体：工作流归属成本组织池、后台任务归属系统池、对话归属个人用户池
        String ownerType;
        String ownerId;
        String ownerName;
        if (scene == AiUsageScene.WORKFLOW) {
            ownerType = UsageOwnerType.ORG.name();
            ownerId = req.costOrgId() != null ? req.costOrgId().toString() : DEFAULT_TARGET_ID;
            ownerName = hasText(req.costOrgName()) ? req.costOrgName().trim() : ownerId;
        } else if (scene == AiUsageScene.SYSTEM) {
            ownerType = UsageOwnerType.SYSTEM.name();
            ownerId = UsageOwnerType.SYSTEM.name();
            ownerName = "后台系统任务";
        } else {
            ownerType = UsageOwnerType.USER.name();
            ownerId = hasText(req.userId()) ? req.userId().trim() : "anonymous";
            ownerName = hasText(req.username()) ? req.username().trim() : ownerId;
        }

        // 双周期原子累加日账本与月账本（UPSERT ON CONFLICT 保证并发扣减无竞态丢失）
        upsertLedger(new LedgerDeltaSpec(
                tid, scene.name(), ownerType, ownerId, ownerName,
                QuotaPeriodType.DAILY.name(), currentPeriodKey(QuotaPeriodType.DAILY.name()),
                promptTokens, completionTokens, cachedTokens, totalTokens, cost
        ));
        upsertLedger(new LedgerDeltaSpec(
                tid, scene.name(), ownerType, ownerId, ownerName,
                QuotaPeriodType.MONTHLY.name(), currentPeriodKey(QuotaPeriodType.MONTHLY.name()),
                promptTokens, completionTokens, cachedTokens, totalTokens, cost
        ));
    }

    private record LedgerDeltaSpec(
            String tenantId,
            String usageScene,
            String ownerType,
            String ownerId,
            String ownerName,
            String periodType,
            String periodKey,
            long promptTokens,
            long completionTokens,
            long cachedTokens,
            long totalTokens,
            BigDecimal estimatedCost
    ) {}

    /**
     * 原子累加指定租户、场景、归属主体与统计周期的 Token 消耗账本（无记录则自动创建）。
     *
     * @param spec 账本增量参数对象
     */
    private void upsertLedger(LedgerDeltaSpec spec) {
        AiTokenUsageLedgerEntity delta = new AiTokenUsageLedgerEntity();
        delta.setId(UuidV7Util.nextId());
        delta.setTenantId(spec.tenantId());
        delta.setUsageScene(spec.usageScene());
        delta.setOwnerType(spec.ownerType());
        delta.setOwnerId(spec.ownerId());
        delta.setOwnerName(spec.ownerName());
        delta.setPeriodType(spec.periodType());
        delta.setPeriodKey(spec.periodKey());
        delta.setPromptTokens(spec.promptTokens());
        delta.setCompletionTokens(spec.completionTokens());
        delta.setCachedTokens(spec.cachedTokens());
        delta.setTotalTokens(spec.totalTokens());
        delta.setEstimatedCost(spec.estimatedCost());
        delta.setRequestCount(1);
        ledgerMapper.upsertIncrement(delta);
    }

    /**
     * 构造带数据权限隔离的 Token 消耗明细流水查询条件。
     *
     * @param tenantId 租户 ID
     * @param query    明细筛选参数
     * @return MyBatis-Plus 查询构造器
     */
    private LambdaQueryWrapper<AiTokenUsageLogEntity> buildUsageLogQuery(String tenantId, UsageLogQuery query) {
        LambdaQueryWrapper<AiTokenUsageLogEntity> wrapper = new LambdaQueryWrapper<AiTokenUsageLogEntity>()
                .eq(AiTokenUsageLogEntity::getTenantId, tenantId)
                .eq(query.usageScene() != null, AiTokenUsageLogEntity::getUsageScene,
                        query.usageScene() != null ? query.usageScene().name() : null)
                .eq(query.costOrgId() != null, AiTokenUsageLogEntity::getCostOrgId, query.costOrgId())
                .like(hasText(query.username()), AiTokenUsageLogEntity::getUsername,
                        hasText(query.username()) ? query.username().trim() : null)
                .like(hasText(query.modelName()), AiTokenUsageLogEntity::getModelName,
                        hasText(query.modelName()) ? query.modelName().trim() : null)
                .ge(query.startTime() != null, AiTokenUsageLogEntity::getCreatedAt, query.startTime())
                .le(query.endTime() != null, AiTokenUsageLogEntity::getCreatedAt, query.endTime())
                .orderByDesc(AiTokenUsageLogEntity::getCreatedAt);
        DataScopeHelper.apply(wrapper, AiTokenUsageLogEntity::getCostOrgId, AiTokenUsageLogEntity::getUserId);
        return wrapper;
    }

    /**
     * 按最宽松原则合并用户命中的多条角色级配额策略（额度取最大值/不限额优先，任一角色为 WARN 则告警放行）。
     *
     * @param matchedRoles 命中的角色配额策略列表
     * @param dailyUsed    今日已消耗 Token 数
     * @param monthlyUsed  本月已消耗 Token 数
     * @return 合并后的有效 Token 配额对象
     */
    private EffectiveTokenQuota mergeRelaxedRolePolicies(
            List<AiTokenQuotaPolicyEntity> matchedRoles,
            long dailyUsed,
            long monthlyUsed
    ) {
        long bestDaily = 0L;
        long bestMonthly = 0L;
        boolean anyWarn = false;
        int minWarnPct = DEFAULT_WARN_PCT;
        // 遍历全部命中角色策略：额度取最宽松上限，告警阈值取最敏感最小值，任一策略允许告警放行则放行
        for (int i = 0; i < matchedRoles.size(); i++) {
            AiTokenQuotaPolicyEntity p = matchedRoles.get(i);
            long d = normalizeLimit(p.getDailyTokenLimit());
            long m = normalizeLimit(p.getMonthlyTokenLimit());
            if (i == 0) {
                bestDaily = d;
                bestMonthly = m;
                minWarnPct = normalizeWarnPct(p.getWarnThresholdPct());
            } else {
                bestDaily = maxRelaxedLimit(bestDaily, d);
                bestMonthly = maxRelaxedLimit(bestMonthly, m);
                minWarnPct = Math.min(minWarnPct, normalizeWarnPct(p.getWarnThresholdPct()));
            }
            if (QuotaExceedAction.WARN.name().equalsIgnoreCase(p.getExceedAction())) {
                anyWarn = true;
            }
        }
        return new EffectiveTokenQuota(
                QuotaScopeType.ROLE,
                bestDaily,
                bestMonthly,
                anyWarn ? QuotaExceedAction.WARN : QuotaExceedAction.BLOCK,
                minWarnPct,
                dailyUsed,
                monthlyUsed
        );
    }

    /**
     * 比较两个配额上限并返回更宽松的值（任意一方为负数不限额时直接返回不限额）。
     *
     * @param a 配额上限 A
     * @param b 配额上限 B
     * @return 更宽松的配额上限
     */
    private long maxRelaxedLimit(long a, long b) {
        if (a < 0 || b < 0) {
            return UNLIMITED;
        }
        return Math.max(a, b);
    }

    /**
     * 将数据库配额策略实体与当前周期已用量组装为生效配额 DTO。
     *
     * @param scope       命中的配额生效维度
     * @param p           配额策略实体
     * @param dailyUsed   今日已用 Token 数
     * @param monthlyUsed 本月已用 Token 数
     * @return 生效的 Token 配额对象
     */
    private EffectiveTokenQuota toEffective(
            QuotaScopeType scope,
            AiTokenQuotaPolicyEntity p,
            long dailyUsed,
            long monthlyUsed
    ) {
        QuotaExceedAction action = QuotaExceedAction.WARN.name().equalsIgnoreCase(p.getExceedAction())
                ? QuotaExceedAction.WARN : QuotaExceedAction.BLOCK;
        return new EffectiveTokenQuota(
                scope,
                normalizeLimit(p.getDailyTokenLimit()),
                normalizeLimit(p.getMonthlyTokenLimit()),
                action,
                normalizeWarnPct(p.getWarnThresholdPct()),
                dailyUsed,
                monthlyUsed
        );
    }

    /**
     * 查询指定主体在当前日/月周期账本中累计消耗的 Token 总量。
     *
     * @param tenantId   租户 ID
     * @param scene      使用场景（CHAT / WORKFLOW / SYSTEM）
     * @param ownerType  账本归属主体类型
     * @param ownerId    账本归属主体 ID
     * @param periodType 统计周期类型（DAILY / MONTHLY）
     * @return 当前周期累计消耗 Token 数
     */
    private long loadLedgerTokens(
            String tenantId,
            String scene,
            String ownerType,
            String ownerId,
            String periodType
    ) {
        if (!hasText(ownerId)) {
            return 0L;
        }
        AiTokenUsageLedgerEntity row = ledgerMapper.selectOne(
                new LambdaQueryWrapper<AiTokenUsageLedgerEntity>()
                        .select(AiTokenUsageLedgerEntity::getTotalTokens)
                        .eq(AiTokenUsageLedgerEntity::getTenantId, tenantId)
                        .eq(AiTokenUsageLedgerEntity::getUsageScene, scene)
                        .eq(AiTokenUsageLedgerEntity::getOwnerType, ownerType)
                        .eq(AiTokenUsageLedgerEntity::getOwnerId, ownerId)
                        .eq(AiTokenUsageLedgerEntity::getPeriodType, periodType)
                        .eq(AiTokenUsageLedgerEntity::getPeriodKey, currentPeriodKey(periodType))
        );
        return row != null ? safeLong(row.getTotalTokens()) : 0L;
    }

    /**
     * 校验配额策略保存请求的必填字段（生效维度及非租户默认维度下的目标对象）。
     *
     * @param req 配额策略保存请求
     */
    private void validateSaveRequest(QuotaPolicySaveRequest req) {
        if (req == null || req.scopeType() == null) {
            // 配额生效维度不能为空
            throw BusinessException.of(PlatformAdminErrorCode.QUOTA_SCOPE_REQUIRED);
        }
        if (req.scopeType() != QuotaScopeType.TENANT_DEFAULT && !hasText(req.targetId())) {
            // 请选择配额目标对象
            throw BusinessException.of(PlatformAdminErrorCode.QUOTA_TARGET_REQUIRED);
        }
    }

    /**
     * 规范化配额目标标识（租户默认统一为 DEFAULT，角色编码统一转为大写）。
     *
     * @param scopeType 配额维度
     * @param raw       原始目标标识
     * @return 规范化后的目标标识
     */
    private String normalizeTargetId(QuotaScopeType scopeType, String raw) {
        if (scopeType == QuotaScopeType.TENANT_DEFAULT) {
            return DEFAULT_TARGET_ID;
        }
        String trimmed = raw.trim();
        return scopeType == QuotaScopeType.ROLE ? trimmed.toUpperCase(Locale.ROOT) : trimmed;
    }

    /**
     * 解析配额目标展示名称（优先使用传入名称，缺省时按维度回退）。
     *
     * @param scopeType 配额维度
     * @param targetId  规范化后的目标 ID
     * @param rawName   原始目标名称
     * @return 展示名称
     */
    private String resolveTargetName(QuotaScopeType scopeType, String targetId, String rawName) {
        if (hasText(rawName)) {
            return rawName.trim();
        }
        return scopeType == QuotaScopeType.TENANT_DEFAULT ? "全租户默认配额" : targetId;
    }

    /**
     * 按配额维度返回默认超限动作（工作流业务池默认告警放行，其余维度默认阻断）。
     *
     * @param scopeType 配额维度
     * @return 默认超限动作枚举
     */
    private QuotaExceedAction defaultExceedAction(QuotaScopeType scopeType) {
        return scopeType == QuotaScopeType.WORKFLOW_ORG ? QuotaExceedAction.WARN : QuotaExceedAction.BLOCK;
    }

    /**
     * 规范化 Token 上限值（空值或负数统一归一化为不限额常量）。
     *
     * @param value 原始配额上限
     * @return 规范化后的上限值
     */
    private long normalizeLimit(Long value) {
        if (value == null || value < 0L) {
            return UNLIMITED;
        }
        return value;
    }

    /**
     * 规范化预警阈值百分比至 {@code [1, 100]} 区间。
     *
     * @param value 原始预警百分比
     * @return 规范化后的预警百分比
     */
    private int normalizeWarnPct(Integer value) {
        if (value == null) {
            return DEFAULT_WARN_PCT;
        }
        return Math.max(1, Math.min(100, value));
    }

    /**
     * 计算指定统计周期对应的当前周期键（日维度 {@code yyyy-MM-dd}，月维度 {@code yyyy-MM}）。
     *
     * @param periodType 统计周期类型
     * @return 周期键字符串
     */
    private String currentPeriodKey(String periodType) {
        LocalDate today = LocalDate.now(DEFAULT_ZONE);
        return QuotaPeriodType.MONTHLY.name().equals(periodType)
                ? today.format(MONTHLY_FMT) : today.format(DAILY_FMT);
    }

    /**
     * 规范化租户 ID，空白时回退为默认租户。
     *
     * @param tenantId 原始租户 ID
     * @return 规范化后的租户 ID
     */
    private String normalizeTenant(String tenantId) {
        return hasText(tenantId) ? tenantId.trim() : TenantConstants.DEFAULT_TENANT;
    }

    /**
     * 空安全获取长整型值，{@code null} 时返回 0。
     *
     * @param val 包装长整型
     * @return 非空长整型值
     */
    private long safeLong(Long val) {
        return val != null ? val : 0L;
    }

    /**
     * 空安全去空白字符串转换，{@code null} 时返回空串。
     *
     * @param val 原始字符串
     * @return 去首尾空白后的非空字符串
     */
    private String safeStr(String val) {
        return val != null ? val.trim() : "";
    }

    /**
     * 按最大长度截断字符串，超出部分直接裁剪。
     *
     * @param val    原始字符串
     * @param maxLen 允许的最大长度
     * @return 截断后的字符串
     */
    private String truncate(String val, int maxLen) {
        if (val.length() <= maxLen) {
            return val;
        }
        return val.substring(0, maxLen);
    }

    /**
     * 判断字符串是否包含非空白字符。
     *
     * @param val 待检查字符串
     * @return 非空且非全空白返回 {@code true}
     */
    private static boolean hasText(String val) {
        return val != null && !val.isBlank();
    }
}
