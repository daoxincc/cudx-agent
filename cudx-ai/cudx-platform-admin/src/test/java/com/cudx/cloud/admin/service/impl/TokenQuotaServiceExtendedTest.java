package com.cudx.cloud.admin.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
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
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.exception.BusinessException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TokenQuotaServiceImpl} 策略 CRUD、账本/流水查询、三场景记账与配额解析扩展单元测试。
 */
@ExtendWith(MockitoExtension.class)
class TokenQuotaServiceExtendedTest {

    @Mock
    private AiTokenQuotaPolicyMapper policyMapper;
    @Mock
    private AiTokenUsageLedgerMapper ledgerMapper;
    @Mock
    private AiTokenUsageLogMapper logMapper;

    private TokenQuotaServiceImpl service;

    @BeforeAll
    static void initMybatisLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, AiTokenQuotaPolicyEntity.class);
        TableInfoHelper.initTableInfo(assistant, AiTokenUsageLedgerEntity.class);
        TableInfoHelper.initTableInfo(assistant, AiTokenUsageLogEntity.class);
    }

    @BeforeEach
    void setUp() {
        service = new TokenQuotaServiceImpl(policyMapper, ledgerMapper, logMapper);
    }

    @Test
    @DisplayName("策略分页、创建、编辑、启停与删除完整路径及边界校验")
    void policyCrud_coversAllBranches() {
        // 校验失败
        assertThrows(BusinessException.class, () -> service.createPolicy("t1", "op", null));
        assertThrows(BusinessException.class, () -> service.createPolicy("t1", "op",
                new TokenQuotaService.QuotaPolicySaveRequest(QuotaScopeType.USER, " ", "", 100L, 1000L, null, 80, "ACTIVE", "")));

        // 重复规则拦截
        when(policyMapper.selectCount(any())).thenReturn(1L);
        assertThrows(BusinessException.class, () -> service.createPolicy("t1", "op",
                new TokenQuotaService.QuotaPolicySaveRequest(QuotaScopeType.TENANT_DEFAULT, null, null, 1000L, 5000L, null, 80, "ACTIVE", "默认")));

        // 正常创建（角色自动大写）
        when(policyMapper.selectCount(any())).thenReturn(0L);
        AiTokenQuotaPolicyEntity created = service.createPolicy("t1", "admin",
                new TokenQuotaService.QuotaPolicySaveRequest(QuotaScopeType.ROLE, "editor", "编辑者", 10000L, -1L, QuotaExceedAction.WARN, 120, "DISABLED", "备注"));
        assertEquals("EDITOR", created.getTargetId());
        assertEquals(-1L, created.getMonthlyTokenLimit());
        assertEquals(100, created.getWarnThresholdPct());
        assertEquals(EnableStatus.DISABLED.name(), created.getStatus());

        // 分页查询
        Page<AiTokenQuotaPolicyEntity> pPage = new Page<>(1, 10);
        pPage.setRecords(List.of(created));
        pPage.setTotal(1);
        when(policyMapper.selectPage(any(), any())).thenReturn(pPage);
        PageResult<AiTokenQuotaPolicyEntity> pageRes = service.pagePolicies("t1",
                new TokenQuotaService.QuotaPolicyQuery(QuotaScopeType.ROLE, "DISABLED", "编辑", 1, 10));
        assertEquals(1, pageRes.total());

        // 编辑：不存在 / 冲突 / 正常更新
        UUID pid = created.getId();
        when(policyMapper.selectOne(any())).thenReturn(null);
        assertThrows(BusinessException.class, () -> service.updatePolicy("t1", pid,
                new TokenQuotaService.QuotaPolicySaveRequest(QuotaScopeType.ROLE, "EDITOR", "编辑", 100L, 200L, null, 80, "ACTIVE", "")));

        when(policyMapper.selectOne(any())).thenReturn(created);
        when(policyMapper.selectCount(any())).thenReturn(1L);
        assertThrows(BusinessException.class, () -> service.updatePolicy("t1", pid,
                new TokenQuotaService.QuotaPolicySaveRequest(QuotaScopeType.ROLE, "EDITOR", "编辑", 100L, 200L, null, 80, "ACTIVE", "")));

        when(policyMapper.selectCount(any())).thenReturn(0L);
        when(policyMapper.selectById(pid)).thenReturn(created);
        assertNotNull(service.updatePolicy("t1", pid,
                new TokenQuotaService.QuotaPolicySaveRequest(QuotaScopeType.ROLE, "EDITOR", "编辑", 200L, 400L, QuotaExceedAction.BLOCK, 85, "ACTIVE", "更新")));

        // 切换状态与删除
        when(policyMapper.update(any())).thenReturn(0).thenReturn(1);
        assertThrows(BusinessException.class, () -> service.togglePolicyStatus("t1", pid, "DISABLED"));
        service.togglePolicyStatus("t1", pid, "ACTIVE");

        when(policyMapper.delete(any())).thenReturn(0).thenReturn(1);
        assertThrows(BusinessException.class, () -> service.deletePolicy("t1", pid));
        service.deletePolicy("t1", pid);
    }

    @Test
    @DisplayName("账本分页、流水汇总、getMyQuota 与 WORKFLOW/SYSTEM/CHAT 三场景记账")
    void ledgerLogsMyQuotaAndRecordUsage() {
        // 1. 账本分页
        AiTokenUsageLedgerEntity ledger = new AiTokenUsageLedgerEntity();
        ledger.setTotalTokens(500L);
        Page<AiTokenUsageLedgerEntity> lPage = new Page<>(1, 10);
        lPage.setRecords(List.of(ledger));
        lPage.setTotal(1);
        when(ledgerMapper.selectPage(any(), any())).thenReturn(lPage);
        assertEquals(1, service.pageLedger("t1",
                new TokenQuotaService.UsageLedgerQuery(AiUsageScene.CHAT, "MONTHLY", "", "alice", 1, 10)).total());

        // 2. 流水汇总
        AiTokenUsageLogEntity log1 = new AiTokenUsageLogEntity();
        log1.setPromptTokens(100L);
        log1.setCompletionTokens(50L);
        log1.setCachedTokens(10L);
        log1.setTotalTokens(150L);
        log1.setEstimatedCost(new BigDecimal("0.012"));
        Page<AiTokenUsageLogEntity> logPage = new Page<>(1, 10);
        logPage.setRecords(List.of(log1));
        logPage.setTotal(1);
        when(logMapper.selectPage(any(), any())).thenReturn(logPage);
        when(logMapper.selectList(any())).thenReturn(List.of(log1));

        TokenQuotaService.UsageLogPageResult logs = service.pageUsageLogs("t1",
                new TokenQuotaService.UsageLogQuery(AiUsageScene.CHAT, null, "alice", "qwen",
                        OffsetDateTime.now().minusDays(1), OffsetDateTime.now(), 1, 10));
        assertEquals(150L, logs.summary().totalTokens());
        assertEquals(new BigDecimal("0.012"), logs.summary().totalEstimatedCost());

        // 3. getMyQuota & resolveEffectiveWorkflowQuota（命中与无策略兜底）
        UUID orgId = UUID.randomUUID();
        when(policyMapper.selectList(any())).thenReturn(List.of());
        when(ledgerMapper.selectOne(any())).thenReturn(ledger);
        TokenQuotaService.MyQuotaOverview my = service.getMyQuota("t1", "u1", orgId, List.of("USER"));
        assertNull(my.matchedScope());
        assertEquals(500L, my.dailyUsedTokens());

        AiTokenQuotaPolicyEntity wfPolicy = new AiTokenQuotaPolicyEntity();
        wfPolicy.setDailyTokenLimit(20000L);
        wfPolicy.setMonthlyTokenLimit(500000L);
        wfPolicy.setExceedAction(QuotaExceedAction.WARN.name());
        wfPolicy.setWarnThresholdPct(75);
        when(policyMapper.selectOne(any())).thenReturn(wfPolicy).thenReturn(null);
        EffectiveTokenQuota wfHit = service.resolveEffectiveWorkflowQuota("t1", orgId);
        assertEquals(QuotaScopeType.WORKFLOW_ORG, wfHit.matchedScope());
        assertEquals(20000L, wfHit.dailyTokenLimit());
        EffectiveTokenQuota wfFallback = service.resolveEffectiveWorkflowQuota("t1", orgId);
        assertNull(wfFallback.matchedScope());

        // 4. recordUsage（null 安全 + WORKFLOW / SYSTEM / CHAT 三场景）
        service.recordUsage(null);
        service.recordUsage(new TokenUsageRecordRequest("t1", AiUsageScene.WORKFLOW, orgId, "研发部",
                "u1", "alice", "WF", "w1", "A".repeat(300), "r1", "tr1", UUID.randomUUID(), "qwen", "OPENAI",
                100, 50, 0, 0, BigDecimal.ONE, 120));
        service.recordUsage(new TokenUsageRecordRequest("t1", AiUsageScene.SYSTEM, null, null,
                null, null, "SYS", "s1", "摘要任务", "r2", "tr2", null, "qwen", "OPENAI",
                80, 20, 10, 100, null, 80));
        service.recordUsage(new TokenUsageRecordRequest("t1", AiUsageScene.CHAT, orgId, "研发部",
                "u1", "alice", "CHAT", "c1", "日常问答", "r3", "tr3", null, "qwen", "OPENAI",
                60, 40, 0, 100, BigDecimal.ZERO, 60));
        verify(logMapper, times(3)).insert(any(AiTokenUsageLogEntity.class));
        verify(ledgerMapper, times(6)).upsertIncrement(any(AiTokenUsageLedgerEntity.class));
    }
}
