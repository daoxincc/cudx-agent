package com.cudx.cloud.admin.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.admin.entity.AiTokenQuotaPolicyEntity;
import com.cudx.cloud.admin.entity.AiTokenUsageLedgerEntity;
import com.cudx.cloud.admin.entity.AiTokenUsageLogEntity;
import com.cudx.cloud.admin.mapper.AiTokenQuotaPolicyMapper;
import com.cudx.cloud.admin.mapper.AiTokenUsageLedgerMapper;
import com.cudx.cloud.admin.mapper.AiTokenUsageLogMapper;
import com.cudx.cloud.api.admin.dto.EffectiveTokenQuota;
import com.cudx.cloud.api.admin.dto.TokenUsageRecordRequest;
import com.cudx.cloud.api.admin.enums.AiUsageScene;
import com.cudx.cloud.api.admin.enums.QuotaExceedAction;
import com.cudx.cloud.api.admin.enums.QuotaScopeType;
import com.cudx.cloud.common.mybatis.handler.PostgresOffsetDateTimeTypeHandler;
import com.cudx.cloud.common.mybatis.handler.PostgresUuidTypeHandler;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TokenQuotaServiceImpl} 多级配额解析优先级、工作流业务池及流水账本累加单元测试。
 */
@ExtendWith(MockitoExtension.class)
class TokenQuotaServiceImplTest {

    @Mock
    private AiTokenQuotaPolicyMapper policyMapper;
    @Mock
    private AiTokenUsageLedgerMapper ledgerMapper;
    @Mock
    private AiTokenUsageLogMapper logMapper;

    private TokenQuotaServiceImpl service;

    @BeforeAll
    static void initMybatisMeta() {
        MybatisConfiguration cfg = new MybatisConfiguration();
        cfg.getTypeHandlerRegistry().register(UUID.class, new PostgresUuidTypeHandler());
        cfg.getTypeHandlerRegistry().register(java.time.OffsetDateTime.class, new PostgresOffsetDateTimeTypeHandler());
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(cfg, "");
        TableInfoHelper.initTableInfo(assistant, AiTokenUsageLedgerEntity.class);
    }

    @BeforeEach
    void setUp() {
        service = new TokenQuotaServiceImpl(policyMapper, ledgerMapper, logMapper);
    }

    @Test
    @DisplayName("个人对话配额按 USER > ROLE > ORG > TENANT_DEFAULT 优先级命中")
    void resolveEffectiveChatQuota_respectsScopePrecedence() {
        UUID orgId = UUID.randomUUID();
        AiTokenQuotaPolicyEntity tenantDefault = policy(QuotaScopeType.TENANT_DEFAULT, "DEFAULT", 50_000L, 1_000_000L, QuotaExceedAction.BLOCK);
        AiTokenQuotaPolicyEntity orgPolicy = policy(QuotaScopeType.ORG, orgId.toString(), 100_000L, 2_000_000L, QuotaExceedAction.BLOCK);
        AiTokenQuotaPolicyEntity rolePolicy = policy(QuotaScopeType.ROLE, "ADMIN", 200_000L, 5_000_000L, QuotaExceedAction.BLOCK);
        AiTokenQuotaPolicyEntity userPolicy = policy(QuotaScopeType.USER, "u-1", 500_000L, -1L, QuotaExceedAction.BLOCK);

        when(ledgerMapper.selectOne(any())).thenReturn(null);
        when(policyMapper.selectList(any())).thenReturn(List.of(tenantDefault, orgPolicy, rolePolicy, userPolicy));

        // 命中 USER（最高优）
        EffectiveTokenQuota userHit = service.resolveEffectiveChatQuota("default", "u-1", orgId, List.of("ADMIN"));
        assertEquals(QuotaScopeType.USER, userHit.matchedScope());
        assertEquals(500_000L, userHit.dailyTokenLimit());
        assertEquals(-1L, userHit.monthlyTokenLimit());

        // 其他管理员用户未配 USER 时命中 ROLE（管理员同样受配额约束）
        EffectiveTokenQuota adminRoleHit = service.resolveEffectiveChatQuota("default", "u-admin2", orgId, List.of("ADMIN"));
        assertEquals(QuotaScopeType.ROLE, adminRoleHit.matchedScope());
        assertEquals(200_000L, adminRoleHit.dailyTokenLimit());

        // 未命中 USER 和 ROLE 时命中 ORG
        EffectiveTokenQuota orgHit = service.resolveEffectiveChatQuota("default", "u-normal", orgId, List.of("USER"));
        assertEquals(QuotaScopeType.ORG, orgHit.matchedScope());
        assertEquals(100_000L, orgHit.dailyTokenLimit());
    }

    @Test
    @DisplayName("多角色同时命中配额规则时按最宽松额度合并（存在 -1 则为不限）")
    void resolveEffectiveChatQuota_mergesMultipleRolesRelaxed() {
        AiTokenQuotaPolicyEntity r1 = policy(QuotaScopeType.ROLE, "ANALYST", 100_000L, 1_000_000L, QuotaExceedAction.BLOCK);
        AiTokenQuotaPolicyEntity r2 = policy(QuotaScopeType.ROLE, "ARCHITECT", 300_000L, -1L, QuotaExceedAction.WARN);
        when(ledgerMapper.selectOne(any())).thenReturn(null);
        when(policyMapper.selectList(any())).thenReturn(List.of(r1, r2));

        EffectiveTokenQuota eff = service.resolveEffectiveChatQuota("default", "u-1", null, List.of("ANALYST", "ARCHITECT"));
        assertEquals(QuotaScopeType.ROLE, eff.matchedScope());
        assertEquals(300_000L, eff.dailyTokenLimit());
        assertEquals(-1L, eff.monthlyTokenLimit());
        assertEquals(QuotaExceedAction.WARN, eff.exceedAction());
    }

    @Test
    @DisplayName("工作流场景消耗写入流水并归属到流程配置的 costOrgId 组织业务池（日+月两条账本）")
    void recordUsage_workflowAttributesToCostOrgAndWritesLog() {
        UUID costOrgId = UUID.randomUUID();
        TokenUsageRecordRequest req = new TokenUsageRecordRequest(
                "default", AiUsageScene.WORKFLOW, costOrgId, "法务部",
                "u-starter", "zhangsan", "WORKFLOW_INSTANCE", "inst-1", "合同智能审核",
                "run-1", "trace-1", UUID.randomUUID(), "gpt-4o", "OPENAI_COMPATIBLE",
                1200L, 800L, 300L, 2000L, BigDecimal.valueOf(0.05), 920L
        );

        service.recordUsage(req);

        ArgumentCaptor<AiTokenUsageLogEntity> logCaptor = ArgumentCaptor.forClass(AiTokenUsageLogEntity.class);
        verify(logMapper).insert(logCaptor.capture());
        assertEquals(costOrgId, logCaptor.getValue().getCostOrgId());
        assertEquals(2000L, logCaptor.getValue().getTotalTokens());
        assertEquals("WORKFLOW", logCaptor.getValue().getUsageScene());

        ArgumentCaptor<AiTokenUsageLedgerEntity> ledgerCaptor = ArgumentCaptor.forClass(AiTokenUsageLedgerEntity.class);
        verify(ledgerMapper, times(2)).upsertIncrement(ledgerCaptor.capture());
        for (AiTokenUsageLedgerEntity delta : ledgerCaptor.getAllValues()) {
            assertEquals("ORG", delta.getOwnerType());
            assertEquals(costOrgId.toString(), delta.getOwnerId());
            assertEquals(2000L, delta.getTotalTokens());
        }
    }

    private AiTokenQuotaPolicyEntity policy(
            QuotaScopeType scope,
            String targetId,
            long daily,
            long monthly,
            QuotaExceedAction action
    ) {
        AiTokenQuotaPolicyEntity e = new AiTokenQuotaPolicyEntity();
        e.setId(UUID.randomUUID());
        e.setTenantId("default");
        e.setScopeType(scope.name());
        e.setTargetId(targetId);
        e.setDailyTokenLimit(daily);
        e.setMonthlyTokenLimit(monthly);
        e.setExceedAction(action.name());
        e.setWarnThresholdPct(80);
        e.setStatus("ACTIVE");
        return e;
    }
}
