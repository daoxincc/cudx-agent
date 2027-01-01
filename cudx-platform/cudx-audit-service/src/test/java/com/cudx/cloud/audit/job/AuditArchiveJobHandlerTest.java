package com.cudx.cloud.audit.job;

import com.cudx.cloud.api.job.model.JobContext;
import com.cudx.cloud.api.job.dto.JobExecuteRequest;
import com.cudx.cloud.api.job.enums.JobBlockStrategy;
import com.cudx.cloud.api.job.model.JobResult;
import com.cudx.cloud.audit.entity.AuditArchiveLogEntity;
import com.cudx.cloud.audit.enums.AuditArchiveStatus;
import com.cudx.cloud.audit.service.AuditService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AuditArchiveJobHandler} 冷热分离定时归档处理器单元测试。
 */
@ExtendWith(MockitoExtension.class)
class AuditArchiveJobHandlerTest {

    @Mock
    private AuditService auditService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void archiveColdHot_parsesRetentionDaysAndSummarizesArchivedCount() {
        AuditArchiveLogEntity batch1 = new AuditArchiveLogEntity();
        batch1.setStatus(AuditArchiveStatus.SUCCESS.name());
        batch1.setRecordCount(120L);
        AuditArchiveLogEntity batch2 = new AuditArchiveLogEntity();
        batch2.setStatus(AuditArchiveStatus.SUCCESS.name());
        batch2.setRecordCount(80L);
        when(auditService.runArchive(90, "cudx-job:auditColdHotArchiveJob")).thenReturn(List.of(batch1, batch2));

        AuditArchiveJobHandler handler = new AuditArchiveJobHandler(auditService, objectMapper);
        JobContext ctx = context("{\"retentionDays\": 90}");

        JobResult res = handler.archiveColdHot(ctx);
        assertTrue(res.ok());
        assertEquals("归档完成，共处理 2 个批次，归档记录 200 条", res.message());
        verify(auditService).runArchive(90, "cudx-job:auditColdHotArchiveJob");
    }

    @Test
    void archiveColdHot_fallsBackToNullWhenParamBlankOrInvalid() {
        when(auditService.runArchive(null, "cudx-job:auditColdHotArchiveJob")).thenReturn(List.of());
        AuditArchiveJobHandler handler = new AuditArchiveJobHandler(auditService, objectMapper);

        JobContext blankCtx = context("");
        assertTrue(handler.archiveColdHot(blankCtx).ok());

        JobContext badCtx = context("{invalid");
        assertTrue(handler.archiveColdHot(badCtx).ok());
        verify(auditService, org.mockito.Mockito.times(2)).runArchive(null, "cudx-job:auditColdHotArchiveJob");
    }

    /** 部分归档失败必须通知调度器，不能把失败批次的候选数算成已归档数。 */
    @Test
    void partialArchiveFailureReportsOnlySuccessfulRecords() {
        var success = new AuditArchiveLogEntity();
        success.setStatus(AuditArchiveStatus.SUCCESS.name());
        success.setRecordCount(12L);
        var skipped = new AuditArchiveLogEntity();
        skipped.setStatus(AuditArchiveStatus.SKIPPED.name());
        var failed = new AuditArchiveLogEntity();
        failed.setStatus(AuditArchiveStatus.FAILED.name());
        failed.setRecordCount(80L);
        when(auditService.runArchive(null, "cudx-job:auditColdHotArchiveJob"))
                .thenReturn(List.of(success, skipped, failed));
        var ctx = context("");

        var result = new AuditArchiveJobHandler(auditService, objectMapper).archiveColdHot(ctx);

        assertFalse(result.ok());
        assertEquals("归档失败，共处理 3 个批次，失败 1 个批次，归档记录 12 条", result.message());
    }

    /** 旧版请求缺少租户时不得退回默认租户。 */
    @Test
    void missingTenantSkipsArchive() {
        JobContext ctx = new JobContext(UUID.randomUUID(), UUID.randomUUID(), "auditColdHotArchiveJob",
                "auditColdHotArchiveJob", "{}", 0, 1, "trace");
        assertFalse(new AuditArchiveJobHandler(auditService, objectMapper).archiveColdHot(ctx).ok());
        org.mockito.Mockito.verifyNoInteractions(auditService);
    }

    /**
     * 构建携带任务租户的归档上下文。
     * @param param 任务参数
     * @return 执行上下文
     */
    private JobContext context(String param) {
        return new JobContext(new JobExecuteRequest(UUID.randomUUID(), UUID.randomUUID(), "auditColdHotArchiveJob",
                "auditColdHotArchiveJob", param, 0, 1, 60, JobBlockStrategy.SERIAL, "tenant-a", "trace"));
    }
}
