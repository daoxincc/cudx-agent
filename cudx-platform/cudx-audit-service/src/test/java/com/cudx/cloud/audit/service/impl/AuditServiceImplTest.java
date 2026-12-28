package com.cudx.cloud.audit.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.dto.AgentAuditEventRequest;
import com.cudx.cloud.api.audit.dto.DataChangeAuditRequest;
import com.cudx.cloud.api.audit.dto.LoginAuditEventRequest;
import com.cudx.cloud.api.audit.enums.LoginAuditEventType;
import com.cudx.cloud.api.audit.enums.LoginAuditMethod;
import com.cudx.cloud.audit.dto.AgentTraceQuery;
import com.cudx.cloud.audit.dto.DataChangeQuery;
import com.cudx.cloud.audit.dto.LoginLogQuery;
import com.cudx.cloud.audit.entity.AuditAgentTraceEntity;
import com.cudx.cloud.audit.entity.AuditAlertEntity;
import com.cudx.cloud.audit.entity.AuditArchiveLogEntity;
import com.cudx.cloud.audit.entity.AuditDataChangeEntity;
import com.cudx.cloud.audit.entity.AuditLoginLogEntity;
import com.cudx.cloud.audit.mapper.AuditAgentTraceMapper;
import com.cudx.cloud.audit.mapper.AuditAlertMapper;
import com.cudx.cloud.audit.mapper.AuditDataChangeMapper;
import com.cudx.cloud.audit.mapper.AuditLoginLogMapper;
import com.cudx.cloud.audit.service.AuditService;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.audit.AuditActionType;
import com.cudx.cloud.common.audit.AuditActorType;
import com.cudx.cloud.common.audit.AuditRiskLevel;
import com.cudx.cloud.common.audit.AuditStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AuditServiceImpl} 审计写入、查询、看板统计与合规导出单元测试。
 */
@ExtendWith(MockitoExtension.class)
class AuditServiceImplTest {

    @Mock
    private AuditDataChangeMapper dataChangeMapper;

    @Mock
    private AuditAgentTraceMapper agentTraceMapper;

    @Mock
    private AuditLoginLogMapper loginLogMapper;

    @Mock
    private AuditAlertMapper alertMapper;

    @Mock
    private AuditHashChainSupport hashChainSupport;

    @Mock
    private AuditAlertSupport alertSupport;

    @Mock
    private AuditArchiveExportSupport archiveExportSupport;

    private AuditServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new AuditServiceImpl(
                dataChangeMapper, agentTraceMapper, loginLogMapper, alertMapper,
                new ObjectMapper(), hashChainSupport, alertSupport, archiveExportSupport
        );
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    void recordDataChange_sanitizesAndChainsHash() {
        assertThrows(BusinessException.class, () -> service.recordDataChange(null));

        when(hashChainSupport.latestDataChangeHash()).thenReturn("prev-1");
        when(hashChainSupport.computeDataChangeHash(any())).thenReturn("hash-1");

        DataChangeAuditRequest req = new DataChangeAuditRequest(
                "tenant-1", "system", "sys_user", "u-1",
                AuditActionType.UPDATE, AuditActorType.USER, "admin-id", "admin", "ADMIN",
                "trace-1", "sess-1", "127.0.0.1", "/api/v1/users",
                Map.of("nickname", "old", "password", "plain-secret"),
                Map.of("nickname", "new", "password", "plain-secret-2"),
                "UPDATE sys_user SET nickname='new'", 1, "改名", "TK-1"
        );

        UUID id = service.recordDataChange(req);
        assertNotNull(id);
        ArgumentCaptor<AuditDataChangeEntity> captor = ArgumentCaptor.forClass(AuditDataChangeEntity.class);
        verify(dataChangeMapper).insert(captor.capture());
        assertEquals("prev-1", captor.getValue().getPrevHash());
        assertEquals("hash-1", captor.getValue().getRecordHash());
        assertTrue(captor.getValue().getAfterData().contains("***"));
    }

    @Test
    void recordAgentEvent_persistsTraceAndEvaluatesAlerts() {
        assertThrows(BusinessException.class, () -> service.recordAgentEvent(null));

        when(hashChainSupport.latestAgentTraceHash()).thenReturn("prev-at");
        when(hashChainSupport.computeAgentTraceHash(any())).thenReturn("hash-at");

        AgentAuditEventRequest req = new AgentAuditEventRequest(
                "tenant-1", "sess-1", "turn-1", null, "tool_call", "trace-1",
                "u-1", "alice", "finance-agent", null, null, null, null,
                "delete_order", Map.of("apiKey", "sk-secret", "id", "123"), "ok",
                AuditRiskLevel.HIGH, "qwen-max", "v1", Map.of("temp", 0.2),
                100, 50, null, new BigDecimal("0.05"), 320L, AuditStatus.SUCCESS,
                null, null, null, null, null, "PII", true, "hit", "in", "out"
        );

        UUID id = service.recordAgentEvent(req);
        assertNotNull(id);
        ArgumentCaptor<AuditAgentTraceEntity> captor = ArgumentCaptor.forClass(AuditAgentTraceEntity.class);
        verify(agentTraceMapper).insert(captor.capture());
        assertEquals("TOOL_CALL", captor.getValue().getStepType());
        assertEquals(150, captor.getValue().getTotalTokens());
        verify(alertSupport).evaluateRealtimeAlerts(captor.getValue());
    }

    @Test
    void queriesTimelineDashboardAndExports_workEndToEnd() {
        UserContextHolder.set(new UserContext(
                "u-admin", "admin", "tenant-1", Set.of("ADMIN"), Set.of("*"), true,
                UUID.randomUUID().toString(), "HQ", DataScopeType.ALL, Set.of()
        ));

        // 1) queryDataChanges + 实时 Diff
        AuditDataChangeEntity dc = new AuditDataChangeEntity();
        dc.setId(UUID.randomUUID());
        dc.setBeforeData("{\"status\":\"DRAFT\"}");
        dc.setAfterData("{\"status\":\"PUBLISHED\"}");
        Page<AuditDataChangeEntity> dcPage = new Page<>(1, 20);
        dcPage.setRecords(List.of(dc));
        dcPage.setTotal(1L);
        when(dataChangeMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(dcPage);

        DataChangeQuery dcQuery = new DataChangeQuery();
        dcQuery.setBizModule("workflow");
        dcQuery.setAction("UPDATE");
        PageResult<AuditService.DataChangeView> dcRes = service.queryDataChanges(dcQuery);
        assertEquals(1L, dcRes.total());
        assertEquals(1, dcRes.records().get(0).changedFields().size());

        // 2) queryAgentTraces & getSessionTimeline
        AuditAgentTraceEntity at = new AuditAgentTraceEntity();
        at.setId(UUID.randomUUID());
        at.setSessionId("sess-1");
        at.setToolArgs("{\"k\":\"v\"}");
        Page<AuditAgentTraceEntity> atPage = new Page<>(1, 20);
        atPage.setRecords(List.of(at));
        atPage.setTotal(1L);
        when(agentTraceMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(atPage);
        when(agentTraceMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(at));

        assertEquals(1L, service.queryAgentTraces(new AgentTraceQuery()).total());
        assertThrows(BusinessException.class, () -> service.getSessionTimeline(" "));
        assertEquals(1, service.getSessionTimeline("sess-1").size());

        // 3) getDashboardStats（强制携带租户过滤）
        when(dataChangeMapper.selectCount(any())).thenReturn(10L);
        when(agentTraceMapper.selectCount(any())).thenReturn(5L);
        when(agentTraceMapper.sumTotalTokens("tenant-1")).thenReturn(1200L);
        when(agentTraceMapper.sumEstimatedCost("tenant-1")).thenReturn(new BigDecimal("1.25"));
        when(alertMapper.selectCount(any())).thenReturn(2L);
        when(archiveExportSupport.getHotRetentionDays()).thenReturn(90);
        when(agentTraceMapper.countGroupByStepType("tenant-1"))
                .thenReturn(List.of(new AuditAgentTraceMapper.CountBucket("LLM_CALL", 5L)));
        when(agentTraceMapper.countGroupByRiskLevel("tenant-1"))
                .thenReturn(List.of(new AuditAgentTraceMapper.CountBucket("LOW", 5L)));

        AuditService.DashboardStats stats = service.getDashboardStats();
        assertEquals(1200L, stats.totalTokens());
        assertEquals(90, stats.hotRetentionDays());
        assertEquals(5L, stats.stepTypeDistribution().get("LLM_CALL"));

        // 4) recordLoginEvent & queryLoginLogs（覆盖 SELF 与 ORG_AND_CHILD 数据权限分支）
        assertThrows(BusinessException.class, () -> service.recordLoginEvent(null));
        UUID loginId = service.recordLoginEvent(new LoginAuditEventRequest(
                "tenant-1", UUID.randomUUID(), "u-1", "alice",
                LoginAuditEventType.LOGIN, LoginAuditMethod.PASSWORD, "cudx-web",
                AuditStatus.SUCCESS, null, "10.0.0.1", "Mozilla/5.0 Chrome/120.0", "trace-1"
        ));
        assertNotNull(loginId);
        verify(loginLogMapper).insert(any(AuditLoginLogEntity.class));
        verify(alertSupport).evaluateLoginAlerts(any());

        AuditLoginLogEntity logEntity = new AuditLoginLogEntity();
        logEntity.setId(loginId);
        logEntity.setUsername("alice");
        Page<AuditLoginLogEntity> logPage = new Page<>(1, 20);
        logPage.setRecords(List.of(logEntity));
        logPage.setTotal(1L);
        when(loginLogMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(logPage);

        UserContextHolder.set(new UserContext(
                "u-1", "alice", "tenant-1", Set.of("USER"), Set.of(), false,
                null, null, DataScopeType.SELF, Set.of()));
        LoginLogQuery loginQuery = new LoginLogQuery();
        loginQuery.setKeyword("alice");
        assertEquals(1L, service.queryLoginLogs(loginQuery).total());

        UUID orgId = UUID.randomUUID();
        UserContextHolder.set(new UserContext(
                "u-1", "alice", "tenant-1", Set.of("MGR"), Set.of(), false,
                orgId.toString(), "ORG1", DataScopeType.ORG_AND_CHILD, Set.of(orgId.toString())));
        assertEquals(1L, service.queryLoginLogs(loginQuery).total());

        // 5) 导出与委托方法
        AuditService.ExportPayload payload = new AuditService.ExportPayload("a.csv", "text/csv", new byte[0]);
        when(archiveExportSupport.buildWatermarkedExport(any())).thenReturn(payload);
        assertEquals(payload, service.exportDataChanges(dcQuery, "admin"));
        assertEquals(payload, service.exportAgentTraces(new AgentTraceQuery(), "admin"));
        assertEquals(payload, service.exportLoginLogs(loginQuery, "admin"));

        when(hashChainSupport.verifyIntegrity()).thenReturn(
                new AuditService.IntegrityVerifyResult(true, OffsetDateTime.now(), null, null));
        assertTrue(service.verifyIntegrity().allIntact());

        when(alertSupport.queryAlerts("OPEN", null, 1, 10)).thenReturn(PageResult.empty(1, 10));
        assertEquals(0L, service.queryAlerts("OPEN", null, 1, 10).total());

        UUID alertId = UUID.randomUUID();
        when(alertSupport.handleAlert(alertId, "RESOLVED", "ok", "admin")).thenReturn(new AuditAlertEntity());
        assertNotNull(service.handleAlert(alertId, "RESOLVED", "ok", "admin"));

        when(archiveExportSupport.listArchiveLogs()).thenReturn(List.of());
        assertTrue(service.listArchiveLogs().isEmpty());

        when(archiveExportSupport.runArchive(30, "admin")).thenReturn(List.of(new AuditArchiveLogEntity()));
        assertEquals(1, service.runArchive(30, "admin").size());

        // 6) 未认证查询按 Fail-Closed 拒绝
        UserContextHolder.clear();
        assertThrows(BusinessException.class, () -> service.queryDataChanges(dcQuery));
        assertThrows(BusinessException.class, () -> service.getDashboardStats());
    }
}
