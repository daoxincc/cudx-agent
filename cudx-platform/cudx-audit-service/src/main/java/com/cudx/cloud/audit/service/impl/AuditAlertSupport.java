package com.cudx.cloud.audit.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.enums.AgentAuditEventType;
import com.cudx.cloud.audit.entity.AuditAgentTraceEntity;
import com.cudx.cloud.audit.entity.AuditAlertEntity;
import com.cudx.cloud.audit.entity.AuditLoginLogEntity;
import com.cudx.cloud.audit.enums.AuditAlertStatus;
import com.cudx.cloud.audit.enums.AuditAlertType;
import com.cudx.cloud.audit.enums.AuditErrorCode;
import com.cudx.cloud.audit.mapper.AuditAgentTraceMapper;
import com.cudx.cloud.audit.mapper.AuditAlertMapper;
import com.cudx.cloud.audit.mapper.AuditLoginLogMapper;
import com.cudx.cloud.audit.service.AuditPolicyService;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.audit.AuditGuardrailType;
import com.cudx.cloud.common.audit.AuditRiskLevel;
import com.cudx.cloud.common.audit.AuditSanitizer;
import com.cudx.cloud.common.audit.AuditStatus;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.CudxBeanUtil;
import com.cudx.cloud.common.util.UuidV7Util;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * 审计实时异常告警协作者：负责安全规则评估、去重告警生成、告警分页查询与处置。
 */
@Slf4j
@Component
public class AuditAlertSupport {

    private final AuditAgentTraceMapper agentTraceMapper;
    private final AuditAlertMapper alertMapper;
    private final AuditLoginLogMapper loginLogMapper;
    private AuditPolicyService policyService;

    @Value("${cudx.audit.alert.session-token-spike-threshold:50000}")
    private long sessionTokenSpikeThreshold;

    @Value("${cudx.audit.alert.tool-failure-window-minutes:10}")
    private int toolFailureWindowMinutes;

    @Value("${cudx.audit.alert.tool-failure-threshold:5}")
    private long toolFailureThreshold;

    @Value("${cudx.audit.alert.guardrail-window-minutes:10}")
    private int guardrailWindowMinutes;

    @Value("${cudx.audit.alert.guardrail-threshold:3}")
    private long guardrailThreshold;

    @Value("${cudx.audit.alert.login-failure-window-minutes:5}")
    private int loginFailureWindowMinutes = 5;

    @Value("${cudx.audit.alert.login-failure-threshold:5}")
    private long loginFailureThreshold = 5;

    /**
     * 构造方法，注入 Agent 轨迹 Mapper、实时告警 Mapper 与登录审计 Mapper。
     *
     * @param agentTraceMapper Agent 审计轨迹 Mapper
     * @param alertMapper      实时异常告警 Mapper
     * @param loginLogMapper   登录审计日志 Mapper
     */
    public AuditAlertSupport(
            AuditAgentTraceMapper agentTraceMapper,
            AuditAlertMapper alertMapper,
            AuditLoginLogMapper loginLogMapper
    ) {
        this.agentTraceMapper = agentTraceMapper;
        this.alertMapper = alertMapper;
        this.loginLogMapper = loginLogMapper;
    }

    /**
     * 可选注入动态审计策略服务（单元测试未装配时自动回退注解默认值）。
     *
     * @param policyService 审计策略服务
     */
    @Autowired(required = false)
    public void setPolicyService(AuditPolicyService policyService) {
        this.policyService = policyService;
    }

    /**
     * 实时异常告警创建命令。
     */
    private record AlertCommand(
            String tenantId,
            String alertType,
            String severity,
            String title,
            String detail,
            String traceId,
            String sessionId,
            String actorName,
            OffsetDateTime dedupSince
    ) {}

    /**
     * 分页查询当前租户的实时异常告警列表。
     *
     * @param status    告警状态（可选）
     * @param alertType 告警类型（可选）
     * @param pageNum   页码，从 1 开始
     * @param pageSize  每页条数
     * @return 告警分页结果
     */
    public PageResult<AuditAlertEntity> queryAlerts(String status, String alertType, int pageNum, int pageSize) {
        int safePage = Math.max(pageNum, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
        String tenantId = UserContextHolder.tenantIdOrDefault();
        LambdaQueryWrapper<AuditAlertEntity> wrapper = new LambdaQueryWrapper<AuditAlertEntity>()
                .eq(AuditAlertEntity::getTenantId, tenantId)
                .eq(hasText(status), AuditAlertEntity::getStatus, status)
                .eq(hasText(alertType), AuditAlertEntity::getAlertType, alertType)
                .orderByDesc(AuditAlertEntity::getCreatedAt);
        Page<AuditAlertEntity> page = alertMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), safePage, safeSize);
    }

    /**
     * 处置当前租户下的指定异常告警并更新处理状态、处理人与备注信息。
     *
     * @param alertId   告警 ID
     * @param status    目标处理状态（ACKNOWLEDGED / RESOLVED / IGNORED）
     * @param comment   处理备注
     * @param handledBy 处理人用户名
     * @return 更新后的告警实体
     */
    @Transactional(rollbackFor = Exception.class)
    public AuditAlertEntity handleAlert(UUID alertId, String status, String comment, String handledBy) {
        String tenantId = UserContextHolder.tenantIdOrDefault();
        AuditAlertEntity alert = alertMapper.selectById(alertId);
        if (alert == null || !Objects.equals(tenantId, defaultIfBlank(alert.getTenantId(), TenantConstants.DEFAULT_TENANT))) {
            // 告警记录不存在
            throw BusinessException.of(AuditErrorCode.ALERT_NOT_FOUND);
        }
        String normalized = defaultIfBlank(status, AuditAlertStatus.ACKNOWLEDGED.name()).toUpperCase(Locale.ROOT);
        if (!AuditAlertStatus.isValidHandleTarget(normalized)) {
            // 无效的告警处理状态：{0}
            throw BusinessException.of(AuditErrorCode.ALERT_INVALID_STATUS, status);
        }
        String operator = defaultIfBlank(handledBy, BuiltInRoleConstants.USERNAME_ADMIN);
        OffsetDateTime handledAt = OffsetDateTime.now();
        // 使用定向局部更新避免并发覆盖告警其他字段
        alertMapper.update(new LambdaUpdateWrapper<AuditAlertEntity>()
                .eq(AuditAlertEntity::getId, alertId)
                .eq(AuditAlertEntity::getTenantId, alert.getTenantId())
                .set(AuditAlertEntity::getStatus, normalized)
                .set(AuditAlertEntity::getHandledBy, operator)
                .set(AuditAlertEntity::getHandledComment, comment)
                .set(AuditAlertEntity::getHandledAt, handledAt));
        alert.setStatus(normalized);
        alert.setHandledBy(operator);
        alert.setHandledComment(comment);
        alert.setHandledAt(handledAt);
        return alert;
    }

    /**
     * 基于新写入的 Agent 审计事件执行实时异常告警规则评估（工具高频失败、Token 飙升、护栏拦截及极高危意图）。
     *
     * @param event 新写入的 Agent 审计轨迹实体
     */
    public void evaluateRealtimeAlerts(AuditAgentTraceEntity event) {
        try {
            String tenantId = defaultIfBlank(event.getTenantId(), TenantConstants.DEFAULT_TENANT);
            AuditPolicyService.PolicySnapshot policy = resolvePolicy(tenantId);
            int toolWin = policy != null ? policy.toolFailureWindowMinutes() : toolFailureWindowMinutes;
            long toolThreshold = policy != null ? policy.toolFailureThreshold() : toolFailureThreshold;
            long tokenSpikeThreshold = policy != null ? policy.sessionTokenSpikeThreshold() : sessionTokenSpikeThreshold;
            int guardWin = policy != null ? policy.guardrailWindowMinutes() : guardrailWindowMinutes;
            long guardThreshold = policy != null ? policy.guardrailThreshold() : guardrailThreshold;

            // 1. 高频工具调用失败告警
            if ((AgentAuditEventType.TOOL_CALL.matches(event.getStepType())
                    || AgentAuditEventType.MCP_CALL.matches(event.getStepType()))
                    && !AuditStatus.SUCCESS.name().equalsIgnoreCase(event.getStatus())) {
                OffsetDateTime windowStart = OffsetDateTime.now().minusMinutes(toolWin);
                long failCount = agentTraceMapper.selectCount(
                        new LambdaQueryWrapper<AuditAgentTraceEntity>()
                                .eq(AuditAgentTraceEntity::getTenantId, tenantId)
                                .in(AuditAgentTraceEntity::getStepType,
                                        List.of(AgentAuditEventType.TOOL_CALL.name(), AgentAuditEventType.MCP_CALL.name()))
                                .ne(AuditAgentTraceEntity::getStatus, AuditStatus.SUCCESS.name())
                                .ge(AuditAgentTraceEntity::getCreatedAt, windowStart)
                );
                if (failCount >= toolThreshold) {
                    createAlertIfAbsent(new AlertCommand(tenantId, AuditAlertType.TOOL_FAILURE_SPIKE.name(), AuditRiskLevel.HIGH.name(),
                            "高频工具调用失败告警",
                            String.format("近 %d 分钟内工具/MCP 调用累计失败 %d 次（最新工具：%s，错误：%s）",
                                    toolWin, failCount, event.getToolName(), event.getErrorMessage()),
                            event.getTraceId(), event.getSessionId(), event.getActorName(), windowStart));
                }
            }

            // 2. 单次会话 Token 异常飙升告警
            if (hasText(event.getSessionId()) && event.getTotalTokens() != null && event.getTotalTokens() > 0) {
                Long sessionTokens = agentTraceMapper.sumSessionTokens(tenantId, event.getSessionId());
                if (sessionTokens != null && sessionTokens >= tokenSpikeThreshold) {
                    OffsetDateTime recent = OffsetDateTime.now().minusHours(1);
                    createAlertIfAbsent(new AlertCommand(tenantId, AuditAlertType.TOKEN_SPIKE.name(), AuditRiskLevel.MEDIUM.name(),
                            "单次会话 Token 消耗异常飙升",
                            String.format("会话 %s 累计 Token 消耗已达 %d（超过告警阈值 %d）",
                                    event.getSessionId(), sessionTokens, tokenSpikeThreshold),
                            event.getTraceId(), event.getSessionId(), event.getActorName(), recent));
                }
            }

            // 3. 安全护栏 / 连续越权拦截告警
            if (Boolean.TRUE.equals(event.getBlocked()) || AgentAuditEventType.GUARDRAIL.matches(event.getStepType())) {
                OffsetDateTime windowStart = OffsetDateTime.now().minusMinutes(guardWin);
                long blockedCount = agentTraceMapper.selectCount(
                        new LambdaQueryWrapper<AuditAgentTraceEntity>()
                                .eq(AuditAgentTraceEntity::getTenantId, tenantId)
                                .eq(AuditAgentTraceEntity::getBlocked, true)
                                .eq(hasText(event.getActorName()), AuditAgentTraceEntity::getActorName, event.getActorName())
                                .ge(AuditAgentTraceEntity::getCreatedAt, windowStart)
                );
                if (blockedCount >= guardThreshold
                        || AuditRiskLevel.CRITICAL.name().equalsIgnoreCase(event.getRiskLevel())) {
                    createAlertIfAbsent(new AlertCommand(tenantId, AuditAlertType.GUARDRAIL_VIOLATION.name(), AuditRiskLevel.CRITICAL.name(),
                            "安全护栏 / 越权访问拦截告警",
                            String.format("操作人 %s 近 %d 分钟内触发安全拦截 %d 次（类型：%s，详情：%s）",
                                    event.getActorName(), guardWin, blockedCount,
                                    event.getGuardrailType(), event.getGuardrailDetail()),
                            event.getTraceId(), event.getSessionId(), event.getActorName(), windowStart));
                }
            }

            // 4. 极高危操作意图或高危工具调用告警
            if ((AgentAuditEventType.USER_INPUT.matches(event.getStepType())
                    || AgentAuditEventType.TOOL_CALL.matches(event.getStepType())
                    || AgentAuditEventType.MCP_CALL.matches(event.getStepType()))
                    && AuditRiskLevel.CRITICAL.name().equalsIgnoreCase(event.getRiskLevel())) {
                OffsetDateTime windowStart = OffsetDateTime.now().minusMinutes(guardWin);
                boolean isTool = !AgentAuditEventType.USER_INPUT.matches(event.getStepType());
                createAlertIfAbsent(new AlertCommand(tenantId, AuditAlertType.HIGH_RISK_INTENT.name(), AuditRiskLevel.CRITICAL.name(),
                        isTool ? "Agent 极高危工具调用告警" : "Agent 极高危操作意图告警",
                        isTool
                                ? String.format("操作人 %s 触发极高危工具调用（工具：%s，类型：%s，详情：%s）",
                                        event.getActorName(),
                                        defaultIfBlank(event.getToolName(), "unknown"),
                                        defaultIfBlank(event.getGuardrailType(), AuditGuardrailType.TOOL_CRITICAL.name()),
                                        defaultIfBlank(event.getGuardrailDetail(), "命中工具极高危风险规则"))
                                : String.format("操作人 %s 发起极高危指令（类型：%s，详情：%s，输入摘要：%s）",
                                        event.getActorName(),
                                        defaultIfBlank(event.getGuardrailType(), AuditGuardrailType.CRITICAL_INTENT.name()),
                                        defaultIfBlank(event.getGuardrailDetail(), "命中极高危风险规则"),
                                        AuditSanitizer.truncate(event.getInputSummary(), 120)),
                        event.getTraceId(), event.getSessionId(), event.getActorName(), windowStart));
            }
        } catch (Exception ex) {
            log.warn("实时异常告警规则评估失败: {}", ex.getMessage());
        }
    }

    /**
     * 基于新写入的登录审计事件评估防暴力破解实时告警（同一账号或同一 IP 短时间连续失败达到阈值即告警）。
     *
     * @param event 新写入的登录审计日志实体
     */
    public void evaluateLoginAlerts(AuditLoginLogEntity event) {
        if (event == null || !AuditStatus.FAILED.name().equalsIgnoreCase(event.getStatus())) {
            return;
        }
        try {
            String tenantId = defaultIfBlank(event.getTenantId(), TenantConstants.DEFAULT_TENANT);
            AuditPolicyService.PolicySnapshot policy = resolvePolicy(tenantId);
            int cfgWindow = policy != null ? policy.loginFailureWindowMinutes() : loginFailureWindowMinutes;
            long cfgThreshold = policy != null ? policy.loginFailureThreshold() : loginFailureThreshold;
            int windowMin = cfgWindow > 0 ? cfgWindow : 5;
            long threshold = cfgThreshold > 0 ? cfgThreshold : 5;
            OffsetDateTime windowStart = OffsetDateTime.now().minusMinutes(windowMin);

            if (hasText(event.getUsername())) {
                long userFailCount = loginLogMapper.selectCount(
                        new LambdaQueryWrapper<AuditLoginLogEntity>()
                                .eq(AuditLoginLogEntity::getTenantId, tenantId)
                                .eq(AuditLoginLogEntity::getUsername, event.getUsername())
                                .eq(AuditLoginLogEntity::getStatus, AuditStatus.FAILED.name())
                                .ge(AuditLoginLogEntity::getCreatedAt, windowStart)
                );
                if (userFailCount >= threshold) {
                    createAlertIfAbsent(new AlertCommand(
                            tenantId,
                            AuditAlertType.LOGIN_BRUTE_FORCE.name(),
                            AuditRiskLevel.HIGH.name(),
                            "账号连续登录失败告警",
                            String.format("账号 %s 近 %d 分钟内连续登录失败 %d 次（来源 IP：%s，最新原因：%s）",
                                    event.getUsername(), windowMin, userFailCount,
                                    defaultIfBlank(event.getClientIp(), "未知"),
                                    defaultIfBlank(event.getFailureReason(), "认证失败")),
                            event.getTraceId(),
                            "login-user:" + event.getUsername(),
                            event.getUsername(),
                            windowStart
                    ));
                }
            }

            if (hasText(event.getClientIp())) {
                long ipFailCount = loginLogMapper.selectCount(
                        new LambdaQueryWrapper<AuditLoginLogEntity>()
                                .eq(AuditLoginLogEntity::getTenantId, tenantId)
                                .eq(AuditLoginLogEntity::getClientIp, event.getClientIp())
                                .eq(AuditLoginLogEntity::getStatus, AuditStatus.FAILED.name())
                                .ge(AuditLoginLogEntity::getCreatedAt, windowStart)
                );
                if (ipFailCount >= threshold) {
                    createAlertIfAbsent(new AlertCommand(
                            tenantId,
                            AuditAlertType.LOGIN_BRUTE_FORCE.name(),
                            AuditRiskLevel.HIGH.name(),
                            "来源 IP 连续登录失败告警",
                            String.format("客户端 IP %s 近 %d 分钟内累计登录失败 %d 次（最新尝试账号：%s）",
                                    event.getClientIp(), windowMin, ipFailCount,
                                    defaultIfBlank(event.getUsername(), "unknown")),
                            event.getTraceId(),
                            "login-ip:" + event.getClientIp(),
                            event.getUsername(),
                            windowStart
                    ));
                }
            }
        } catch (Exception ex) {
            log.warn("登录防暴力破解告警评估失败: {}", ex.getMessage());
        }
    }

    /**
     * 在去重时间窗口内不存在同类未关闭告警时创建新的实时异常告警。
     *
     * @param cmd 告警创建命令
     */
    private void createAlertIfAbsent(AlertCommand cmd) {
        String tenantId = defaultIfBlank(cmd.tenantId(), TenantConstants.DEFAULT_TENANT);
        long existing = alertMapper.selectCount(
                new LambdaQueryWrapper<AuditAlertEntity>()
                        .eq(AuditAlertEntity::getTenantId, tenantId)
                        .eq(AuditAlertEntity::getAlertType, cmd.alertType())
                        .eq(AuditAlertEntity::getStatus, AuditAlertStatus.OPEN.name())
                        .eq(hasText(cmd.sessionId()), AuditAlertEntity::getSessionId, cmd.sessionId())
                        .ge(AuditAlertEntity::getCreatedAt, cmd.dedupSince())
        );
        if (existing > 0) {
            return;
        }
        AuditAlertEntity alert = new AuditAlertEntity();
        CudxBeanUtil.copyProperties(cmd, alert);
        alert.setId(UuidV7Util.nextId());
        alert.setTenantId(tenantId);
        alert.setStatus(AuditAlertStatus.OPEN.name());
        alertMapper.insert(alert);
    }

    /**
     * 解析指定租户生效的动态审计策略，策略服务未装配时返回 {@code null}。
     *
     * @param tenantId 租户标识
     * @return 策略快照或 {@code null}
     */
    private AuditPolicyService.PolicySnapshot resolvePolicy(String tenantId) {
        return policyService != null ? policyService.getEffectivePolicy(tenantId) : null;
    }

    /**
     * 判断字符串是否包含非空白字符。
     *
     * @param val 待校验字符串
     * @return 非空白返回 {@code true}
     */
    private static boolean hasText(String val) {
        return val != null && !val.isBlank();
    }

    /**
     * 若字符串为空白则返回回退值，否则返回去首尾空白后的原值。
     *
     * @param val      原始字符串
     * @param fallback 回退默认值
     * @return 归一化后的字符串
     */
    private static String defaultIfBlank(String val, String fallback) {
        return hasText(val) ? val.trim() : fallback;
    }
}
