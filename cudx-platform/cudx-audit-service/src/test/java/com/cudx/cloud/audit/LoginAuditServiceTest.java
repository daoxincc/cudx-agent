package com.cudx.cloud.audit;

import com.cudx.cloud.audit.entity.AuditAlertEntity;
import com.cudx.cloud.audit.entity.AuditLoginLogEntity;
import com.cudx.cloud.audit.mapper.AuditAgentTraceMapper;
import com.cudx.cloud.audit.mapper.AuditAlertMapper;
import com.cudx.cloud.audit.mapper.AuditArchiveLogMapper;
import com.cudx.cloud.audit.mapper.AuditDataChangeMapper;
import com.cudx.cloud.audit.mapper.AuditLoginLogMapper;
import com.cudx.cloud.audit.service.AuditService;
import com.cudx.cloud.audit.service.impl.AuditAlertSupport;
import com.cudx.cloud.audit.service.impl.AuditArchiveExportSupport;
import com.cudx.cloud.audit.util.UserAgentParser;
import com.cudx.cloud.common.audit.AuditStatus;
import com.cudx.cloud.common.util.UuidV7Util;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 登录审计核心逻辑单元测试（User-Agent 解析、防暴力破解告警与带水印合规导出）。
 */
@ExtendWith(MockitoExtension.class)
class LoginAuditServiceTest {

    @Mock
    private AuditAgentTraceMapper agentTraceMapper;

    @Mock
    private AuditAlertMapper alertMapper;

    @Mock
    private AuditLoginLogMapper loginLogMapper;

    @Mock
    private AuditDataChangeMapper dataChangeMapper;

    @Mock
    private AuditArchiveLogMapper archiveLogMapper;

    @Test
    void parseUserAgentShouldRecognizeCommonBrowsersAndOs() {
        UserAgentParser.ClientInfo edgeWin = UserAgentParser.parse(
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0.0.0 Safari/537.36 Edg/126.0.0.0");
        assertEquals("Edge", edgeWin.browser());
        assertEquals("Windows", edgeWin.os());

        UserAgentParser.ClientInfo safariMac = UserAgentParser.parse(
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 Safari/605.1.15");
        assertEquals("Safari", safariMac.browser());
        assertEquals("macOS", safariMac.os());

        UserAgentParser.ClientInfo curl = UserAgentParser.parse("curl/8.5.0");
        assertEquals("cURL", curl.browser());
    }

    @Test
    void evaluateLoginAlertsShouldTriggerBruteForceAlertWhenThresholdReached() {
        AuditAlertSupport alertSupport = new AuditAlertSupport(agentTraceMapper, alertMapper, loginLogMapper);
        AuditLoginLogEntity failedEvent = new AuditLoginLogEntity();
        failedEvent.setId(UuidV7Util.nextId());
        failedEvent.setTenantId("default");
        failedEvent.setUsername("admin");
        failedEvent.setClientIp("203.0.113.10");
        failedEvent.setStatus(AuditStatus.FAILED.name());
        failedEvent.setFailureReason("用户名或密码错误");
        failedEvent.setTraceId("trace-login-1");

        // 模拟账号维度与 IP 维度近 5 分钟均失败 5 次，且窗口内暂无未关闭告警
        when(loginLogMapper.selectCount(any())).thenReturn(5L);
        when(alertMapper.selectCount(any())).thenReturn(0L);

        alertSupport.evaluateLoginAlerts(failedEvent);

        ArgumentCaptor<AuditAlertEntity> captor = ArgumentCaptor.forClass(AuditAlertEntity.class);
        verify(alertMapper, times(2)).insert(captor.capture());
        List<AuditAlertEntity> alerts = captor.getAllValues();
        assertTrue(alerts.stream().allMatch(a -> "LOGIN_BRUTE_FORCE".equals(a.getAlertType())));
    }

    @Test
    void evaluateLoginAlertsShouldIgnoreSuccessEvents() {
        AuditAlertSupport alertSupport = new AuditAlertSupport(agentTraceMapper, alertMapper, loginLogMapper);
        AuditLoginLogEntity successEvent = new AuditLoginLogEntity();
        successEvent.setStatus(AuditStatus.SUCCESS.name());
        successEvent.setUsername("admin");

        alertSupport.evaluateLoginAlerts(successEvent);

        verify(loginLogMapper, never()).selectCount(any());
        verify(alertMapper, never()).insert(any(AuditAlertEntity.class));
    }

    @Test
    void exportLoginLogsShouldIncludeWatermarkAndSha256Checksum() {
        AuditArchiveExportSupport support = new AuditArchiveExportSupport(
                dataChangeMapper, agentTraceMapper, loginLogMapper, archiveLogMapper, new ObjectMapper());
        AuditService.LoginLogView row = new AuditService.LoginLogView(
                UuidV7Util.nextId(), "default", null, "10000000-0000-0000-0000-000000000001",
                "admin", "LOGIN", "PASSWORD", "cudx-web", "SUCCESS", null,
                "127.0.0.1", "Mozilla/5.0", "Chrome", "Windows", "trace-123", false, OffsetDateTime.now()
        );

        AuditService.ExportPayload payload = support.buildWatermarkedExport(
                new AuditArchiveExportSupport.ExportContext(
                        "login-logs", "csv", "admin", List.of(row),
                        AuditArchiveExportSupport.ExportCategory.LOGIN_LOG
                )
        );

        String csv = new String(payload.content(), StandardCharsets.UTF_8);
        assertTrue(payload.filename().startsWith("login-logs-"));
        assertTrue(payload.filename().endsWith(".csv"));
        assertTrue(csv.contains("CUDX AUDIT COMPLIANCE EXPORT"));
        assertTrue(csv.contains("CreatedAt,Username,UserId,EventType,LoginMethod,Status"));
        assertTrue(csv.contains("admin"));
        assertTrue(csv.contains("# SHA256_CHECKSUM="));
    }
}
