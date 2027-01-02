package com.cudx.cloud.audit.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.enums.AgentAuditEventType;
import com.cudx.cloud.audit.entity.AuditAgentTraceEntity;
import com.cudx.cloud.audit.entity.AuditAlertEntity;
import com.cudx.cloud.audit.entity.AuditArchiveLogEntity;
import com.cudx.cloud.audit.entity.AuditDataChangeEntity;
import com.cudx.cloud.audit.entity.AuditLoginLogEntity;
import com.cudx.cloud.audit.enums.AuditCategory;
import com.cudx.cloud.audit.mapper.AuditAgentTraceMapper;
import com.cudx.cloud.audit.mapper.AuditAlertMapper;
import com.cudx.cloud.audit.mapper.AuditArchiveLogMapper;
import com.cudx.cloud.audit.mapper.AuditDataChangeMapper;
import com.cudx.cloud.audit.mapper.AuditLoginLogMapper;
import com.cudx.cloud.audit.service.AuditService;
import com.cudx.cloud.common.audit.AuditRiskLevel;
import com.cudx.cloud.common.audit.AuditStatus;
import com.cudx.cloud.audit.enums.AuditAlertType;
import com.cudx.cloud.audit.enums.AuditArchiveStatus;
import com.cudx.cloud.audit.enums.AuditErrorCode;
import org.mockito.ArgumentCaptor;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.export.core.ExcelExporter;
import com.cudx.cloud.export.model.ExportFile;
import com.cudx.cloud.export.model.ExportSheetSpec;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AuditArchiveExportSupport} 与 {@link AuditAlertSupport} 冷热归档、水印导出与实时告警单元测试。
 */
@ExtendWith(MockitoExtension.class)
class AuditArchiveAndAlertSupportTest {

    @Mock
    private AuditDataChangeMapper dataChangeMapper;
    @Mock
    private AuditAgentTraceMapper agentTraceMapper;
    @Mock
    private AuditLoginLogMapper loginLogMapper;
    @Mock
    private AuditArchiveLogMapper archiveLogMapper;
    @Mock
    private AuditAlertMapper alertMapper;
    @Mock
    private ExcelExporter excelExporter;

    private AuditArchiveExportSupport archiveSupport;
    private AuditAlertSupport alertSupport;

    @BeforeAll
    static void initMybatisLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, AuditDataChangeEntity.class);
        TableInfoHelper.initTableInfo(assistant, AuditAgentTraceEntity.class);
        TableInfoHelper.initTableInfo(assistant, AuditLoginLogEntity.class);
        TableInfoHelper.initTableInfo(assistant, AuditArchiveLogEntity.class);
        TableInfoHelper.initTableInfo(assistant, AuditAlertEntity.class);
    }

    @BeforeEach
    void setUp(@TempDir Path tempDir) {
        archiveSupport = new AuditArchiveExportSupport(
                dataChangeMapper, agentTraceMapper, loginLogMapper, archiveLogMapper, new ObjectMapper());
        ReflectionTestUtils.setField(archiveSupport, "hotRetentionDays", 90);
        ReflectionTestUtils.setField(archiveSupport, "archiveDir", tempDir.toString());

        alertSupport = new AuditAlertSupport(agentTraceMapper, alertMapper, loginLogMapper);
        ReflectionTestUtils.setField(alertSupport, "sessionTokenSpikeThreshold", 5000L);
        ReflectionTestUtils.setField(alertSupport, "toolFailureWindowMinutes", 10);
        ReflectionTestUtils.setField(alertSupport, "toolFailureThreshold", 2L);
        ReflectionTestUtils.setField(alertSupport, "guardrailWindowMinutes", 10);
        ReflectionTestUtils.setField(alertSupport, "guardrailThreshold", 2L);
        ReflectionTestUtils.setField(alertSupport, "loginFailureWindowMinutes", 5);
        ReflectionTestUtils.setField(alertSupport, "loginFailureThreshold", 3L);
    }

    @Test
    @DisplayName("冷热归档支持数据变更、Agent 轨迹与登录日志三表归档及空数据跳过")
    void runArchive_archivesAllThreeCategories() {
        assertEquals(90, archiveSupport.getHotRetentionDays());

        AuditDataChangeEntity dc = new AuditDataChangeEntity();
        dc.setId(UUID.randomUUID());
        dc.setSeqNo(1L);
        AuditAgentTraceEntity trace = new AuditAgentTraceEntity();
        trace.setId(UUID.randomUUID());
        trace.setSeqNo(2L);
        AuditLoginLogEntity login = new AuditLoginLogEntity();
        login.setId(UUID.randomUUID());

        when(dataChangeMapper.selectList(any())).thenReturn(List.of(dc));
        when(agentTraceMapper.selectList(any())).thenReturn(List.of(trace));
        when(loginLogMapper.selectList(any())).thenReturn(List.of(login));

        List<AuditArchiveLogEntity> logs = archiveSupport.runArchive(30, "admin");
        assertEquals(3, logs.size());
        assertTrue(logs.stream().allMatch(l -> AuditArchiveStatus.SUCCESS.name().equals(l.getStatus())));

        // 空记录归档跳过
        when(dataChangeMapper.selectList(any())).thenReturn(List.of());
        when(agentTraceMapper.selectList(any())).thenReturn(List.of());
        when(loginLogMapper.selectList(any())).thenReturn(List.of());
        List<AuditArchiveLogEntity> skipped = archiveSupport.runArchive(null, "");
        assertEquals(3, skipped.size());
        assertTrue(skipped.stream().allMatch(l -> AuditArchiveStatus.SKIPPED.name().equals(l.getStatus())));

        when(archiveLogMapper.selectList(any())).thenReturn(logs);
        assertEquals(3, archiveSupport.listArchiveLogs().size());
    }

    @Test
    @DisplayName("合规水印导出支持 JSON 与三种分类 XLSX 电子表格，未装配 ExcelExporter 时抛异常")
    void buildWatermarkedExport_supportsJsonAndAllExcelCategories() {
        // JSON 导出
        AuditService.ExportPayload jsonPayload = archiveSupport.buildWatermarkedExport(
                new AuditArchiveExportSupport.ExportContext("audit", "json", "auditor",
                        List.of(Map.of("seqNo", 1, "action", "UPDATE")),
                        AuditCategory.DATA_CHANGE));
        assertTrue(jsonPayload.filename().endsWith(".json"));
        assertTrue(jsonPayload.content().length > 0);

        // 未注入 ExcelExporter 报 IllegalStateException
        assertThrows(IllegalStateException.class, () -> archiveSupport.buildWatermarkedExport(
                new AuditArchiveExportSupport.ExportContext("audit", "xlsx", "auditor", List.of(),
                        AuditCategory.DATA_CHANGE)));

        // 注入 ExcelExporter 后三类表格均正常导出
        archiveSupport.setExcelExporter(excelExporter);
        when(excelExporter.exportFile(any(), any(ExportSheetSpec.class)))
                .thenReturn(new ExportFile("audit.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", new byte[]{1, 2}));

        assertNotNull(archiveSupport.buildWatermarkedExport(new AuditArchiveExportSupport.ExportContext(
                "dc", "xlsx", "auditor", List.of(), AuditCategory.DATA_CHANGE)));
        assertNotNull(archiveSupport.buildWatermarkedExport(new AuditArchiveExportSupport.ExportContext(
                "trace", "xlsx", "auditor", List.of(), AuditCategory.AGENT_TRACE)));
        assertNotNull(archiveSupport.buildWatermarkedExport(new AuditArchiveExportSupport.ExportContext(
                "login", "xlsx", "auditor", List.of(), AuditCategory.LOGIN_LOG)));
    }

    @Test
    @DisplayName("实时告警覆盖分页、处置校验、Agent 四类安全规则与登录防暴力破解规则")
    void alertSupport_evaluatesAllRulesAndHandlesAlerts() {
        // 分页与处置
        AuditAlertEntity alert = new AuditAlertEntity();
        alert.setId(UUID.randomUUID());
        alert.setTenantId("default");
        Page<AuditAlertEntity> p = new Page<>(1, 10);
        p.setRecords(List.of(alert));
        p.setTotal(1);
        when(alertMapper.selectPage(any(), any())).thenReturn(p);
        assertEquals(1, alertSupport.queryAlerts("OPEN", "TOKEN_SPIKE", 1, 10).total());

        when(alertMapper.selectById(alert.getId())).thenReturn(null);
        assertThrows(BusinessException.class, () -> alertSupport.handleAlert(alert.getId(), "RESOLVED", "ok", "admin"));

        // 跨租户告警处置应被拒绝
        AuditAlertEntity foreignAlert = new AuditAlertEntity();
        foreignAlert.setId(UUID.randomUUID());
        foreignAlert.setTenantId("tenant-other");
        when(alertMapper.selectById(foreignAlert.getId())).thenReturn(foreignAlert);
        BusinessException crossTenantEx = assertThrows(BusinessException.class,
                () -> alertSupport.handleAlert(foreignAlert.getId(), "RESOLVED", "ok", "admin"));
        assertEquals(AuditErrorCode.ALERT_NOT_FOUND.messageCode(), crossTenantEx.getMessageCode());

        when(alertMapper.selectById(alert.getId())).thenReturn(alert);
        assertThrows(BusinessException.class, () -> alertSupport.handleAlert(alert.getId(), "INVALID_ST", "ok", "admin"));
        AuditAlertEntity handled = alertSupport.handleAlert(alert.getId(), "RESOLVED", "已核查", "sec-ops");
        assertEquals("RESOLVED", handled.getStatus());
        verify(alertMapper).update(any());

        // Agent 4 类实时告警同时命中（TOOL_CALL + FAILED + 高 Token + blocked + CRITICAL）
        AuditAgentTraceEntity event = new AuditAgentTraceEntity();
        event.setTenantId("default");
        event.setStepType(AgentAuditEventType.TOOL_CALL.name());
        event.setStatus(AuditStatus.FAILED.name());
        event.setToolName("delete_db");
        event.setErrorMessage("denied");
        event.setSessionId("sess-1");
        event.setTotalTokens(1000);
        event.setBlocked(true);
        event.setRiskLevel(AuditRiskLevel.CRITICAL.name());
        event.setActorName("alice");
        event.setTraceId("tr-1");

        when(agentTraceMapper.selectCount(any())).thenReturn(5L);
        when(agentTraceMapper.sumSessionTokens("default", "sess-1")).thenReturn(9000L);
        when(alertMapper.selectCount(any())).thenReturn(0L);
        alertSupport.evaluateRealtimeAlerts(event);
        var realtime = ArgumentCaptor.forClass(AuditAlertEntity.class);
        verify(alertMapper, times(4)).insert(realtime.capture());
        assertEquals(java.util.Set.of(AuditAlertType.TOOL_FAILURE_SPIKE.name(), AuditAlertType.TOKEN_SPIKE.name(),
                        AuditAlertType.GUARDRAIL_VIOLATION.name(), AuditAlertType.HIGH_RISK_INTENT.name()),
                realtime.getAllValues().stream().map(AuditAlertEntity::getAlertType).collect(java.util.stream.Collectors.toSet()));

        // 登录防暴力破解告警（同账号 + 同 IP）
        AuditLoginLogEntity loginFail = new AuditLoginLogEntity();
        loginFail.setTenantId("default");
        loginFail.setUsername("bob");
        loginFail.setClientIp("10.0.0.9");
        loginFail.setStatus(AuditStatus.FAILED.name());
        loginFail.setFailureReason("bad password");
        when(loginLogMapper.selectCount(any())).thenReturn(5L);
        alertSupport.evaluateLoginAlerts(loginFail);
        var alerts = ArgumentCaptor.forClass(AuditAlertEntity.class);
        verify(alertMapper, times(6)).insert(alerts.capture());
        assertEquals(2L, alerts.getAllValues().stream()
                .filter(entry -> AuditAlertType.LOGIN_BRUTE_FORCE.name().equals(entry.getAlertType())).count());

        // 成功登录不触发
        AuditLoginLogEntity loginOk = new AuditLoginLogEntity();
        loginOk.setStatus(AuditStatus.SUCCESS.name());
        loginOk.setTenantId(loginFail.getTenantId());
        loginOk.setUsername(loginFail.getUsername());
        loginOk.setClientIp(loginFail.getClientIp());
        alertSupport.evaluateLoginAlerts(loginOk);
        verify(alertMapper, times(6)).insert(any(AuditAlertEntity.class));
    }

    /**
     * 标记失败时只移除本次写出的文件。
     *
     * @param dir 隔离的归档目录
     * @throws IOException 测试文件操作失败
     */
    @Test
    void failedMarkPreservesExistingFiles(@TempDir Path dir) throws IOException {
        ReflectionTestUtils.setField(archiveSupport, "archiveDir", dir.toString());
        Path existing = Files.writeString(dir.resolve("previous.jsonl"), "previous");
        AuditDataChangeEntity row = new AuditDataChangeEntity();
        row.setId(UUID.randomUUID());
        when(dataChangeMapper.selectList(any())).thenReturn(List.of(row));
        when(dataChangeMapper.update(any())).thenThrow(new IllegalStateException("模拟标记失败"));

        var logs = archiveSupport.runArchive(30, "admin");
        verify(dataChangeMapper).update(any());
        assertEquals(1, logs.stream().filter(log -> AuditArchiveStatus.FAILED.name().equals(log.getStatus())).count());
        try (var files = Files.list(dir)) {
            assertEquals(List.of(existing), files.toList());
        }
        assertEquals("previous", Files.readString(existing));
    }

    @Test
    @DisplayName("受控归档文件下载支持正常下载并阻断路径穿越与无效批次")
    void downloadArchive_enforcesPathBoundaryAndStatus(@TempDir Path dir) throws IOException {
        ReflectionTestUtils.setField(archiveSupport, "archiveDir", dir.toString());
        Path validFile = Files.writeString(dir.resolve("data_change-archive-1.jsonl"), "{\"id\":1}\n");

        UUID validId = UUID.randomUUID();
        AuditArchiveLogEntity validLog = new AuditArchiveLogEntity();
        validLog.setId(validId);
        validLog.setTenantId("default");
        validLog.setStatus(AuditArchiveStatus.SUCCESS.name());
        validLog.setArchivePath(validFile.toString());
        when(archiveLogMapper.selectOne(any())).thenReturn(validLog);

        AuditService.ExportPayload downloaded = archiveSupport.downloadArchive(validId);
        assertEquals("data_change-archive-1.jsonl", downloaded.filename());
        assertEquals("{\"id\":1}\n", new String(downloaded.content(), java.nio.charset.StandardCharsets.UTF_8));

        // 路径穿越攻击应被拒绝
        AuditArchiveLogEntity escapeLog = new AuditArchiveLogEntity();
        escapeLog.setId(UUID.randomUUID());
        escapeLog.setTenantId("default");
        escapeLog.setStatus(AuditArchiveStatus.SUCCESS.name());
        escapeLog.setArchivePath(dir.resolve("../outside.jsonl").toString());
        when(archiveLogMapper.selectOne(any())).thenReturn(escapeLog);
        BusinessException traversalEx = assertThrows(BusinessException.class,
                () -> archiveSupport.downloadArchive(escapeLog.getId()));
        assertEquals(AuditErrorCode.ARCHIVE_FILE_UNAVAILABLE.messageCode(), traversalEx.getMessageCode());

        // 归档记录不存在（含跨租户）应返回 ARCHIVE_NOT_FOUND
        when(archiveLogMapper.selectOne(any())).thenReturn(null);
        BusinessException notFoundEx = assertThrows(BusinessException.class,
                () -> archiveSupport.downloadArchive(UUID.randomUUID()));
        assertEquals(AuditErrorCode.ARCHIVE_NOT_FOUND.messageCode(), notFoundEx.getMessageCode());
    }
}
