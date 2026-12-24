package com.cudx.cloud.audit.job;

import com.cudx.cloud.api.job.model.JobContext;
import com.cudx.cloud.api.job.model.JobResult;
import com.cudx.cloud.audit.entity.AuditArchiveLogEntity;
import com.cudx.cloud.audit.service.AuditService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.UUID;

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
        batch1.setRecordCount(120L);
        AuditArchiveLogEntity batch2 = new AuditArchiveLogEntity();
        batch2.setRecordCount(80L);
        when(auditService.runArchive(90, "cudx-job:auditColdHotArchiveJob")).thenReturn(List.of(batch1, batch2));

        AuditArchiveJobHandler handler = new AuditArchiveJobHandler(auditService, objectMapper);
        JobContext ctx = new JobContext(
                UUID.randomUUID(), UUID.randomUUID(), "auditColdHotArchiveJob", "auditColdHotArchiveJob",
                "{\"retentionDays\": 90}", 0, 1, "trace-1");

        JobResult res = handler.archiveColdHot(ctx);
        assertTrue(res.ok());
        assertTrue(res.message().contains("200"));
        verify(auditService).runArchive(90, "cudx-job:auditColdHotArchiveJob");
    }

    @Test
    void archiveColdHot_fallsBackToNullWhenParamBlankOrInvalid() {
        when(auditService.runArchive(null, "cudx-job:auditColdHotArchiveJob")).thenReturn(List.of());
        AuditArchiveJobHandler handler = new AuditArchiveJobHandler(auditService, objectMapper);

        JobContext blankCtx = new JobContext(
                UUID.randomUUID(), UUID.randomUUID(), "auditColdHotArchiveJob", "auditColdHotArchiveJob",
                "", 0, 1, "trace-2");
        assertTrue(handler.archiveColdHot(blankCtx).ok());

        JobContext badCtx = new JobContext(
                UUID.randomUUID(), UUID.randomUUID(), "auditColdHotArchiveJob", "auditColdHotArchiveJob",
                "{invalid", 0, 1, "trace-3");
        assertTrue(handler.archiveColdHot(badCtx).ok());
    }
}
