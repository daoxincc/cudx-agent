package com.cudx.cloud.job.job;

import com.cudx.cloud.api.job.model.JobContext;
import com.cudx.cloud.api.job.model.JobResult;
import com.cudx.cloud.job.service.JobLogService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link JobLogCleanHandler} 内置日志清理处理器单元测试。
 */
@ExtendWith(MockitoExtension.class)
class JobLogCleanHandlerTest {

    @Mock
    private JobLogService jobLogService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void cleanExpiredLogs_usesCustomRetentionDaysFromJsonParam() {
        when(jobLogService.cleanForExecution(any(), eq(15))).thenReturn(42);
        JobLogCleanHandler handler = new JobLogCleanHandler(jobLogService, objectMapper);
        JobContext ctx = new JobContext(
                UUID.randomUUID(), UUID.randomUUID(), "jobLogCleanJob", "jobLogCleanJob",
                "{\"retentionDays\": 15}", 0, 1, "trace-1");

        JobResult result = handler.cleanExpiredLogs(ctx);

        verify(jobLogService).cleanForExecution(ctx.getLogId(), 15);
        assertTrue(result.ok());
        assertTrue(result.message().contains("42"));
        assertTrue(result.message().contains("15"));

        JobContext text = new JobContext(
                UUID.randomUUID(), UUID.randomUUID(), JobLogService.CLEAN_HANDLER, JobLogService.CLEAN_HANDLER,
                "{\"retentionDays\": \"15\"}", 0, 1, "trace-text");
        assertTrue(handler.cleanExpiredLogs(text).ok());
        verify(jobLogService).cleanForExecution(text.getLogId(), 15);
    }

    @Test
    void cleanExpiredLogs_fallsBackTo30DaysWhenParamBlankOrInvalid() {
        when(jobLogService.cleanForExecution(any(), eq(30))).thenReturn(7);
        JobLogCleanHandler handler = new JobLogCleanHandler(jobLogService, objectMapper);

        JobContext blankCtx = new JobContext(
                UUID.randomUUID(), UUID.randomUUID(), "jobLogCleanJob", "jobLogCleanJob", "  ", 0, 1, "trace-2");
        assertTrue(handler.cleanExpiredLogs(blankCtx).ok());

        JobContext invalidJsonCtx = new JobContext(
                UUID.randomUUID(), UUID.randomUUID(), "jobLogCleanJob", "jobLogCleanJob", "{not-json", 0, 1, "trace-3");
        assertTrue(handler.cleanExpiredLogs(invalidJsonCtx).ok());

        JobContext nonPositiveCtx = new JobContext(
                UUID.randomUUID(), UUID.randomUUID(), "jobLogCleanJob", "jobLogCleanJob", "{\"retentionDays\": -5}", 0, 1, "trace-4");
        assertTrue(handler.cleanExpiredLogs(nonPositiveCtx).ok());
    }

    /** 非整数不得通过隐式转换将保留期缩短为一天。 */
    @Test
    void cleanExpiredLogs_doesNotCoerceInvalidDaysToOne() {
        JobLogCleanHandler handler = new JobLogCleanHandler(jobLogService, objectMapper);
        for (String value : List.of("true", "1.9", "4294967297")) {
            JobContext context = new JobContext(
                    UUID.randomUUID(), UUID.randomUUID(), JobLogService.CLEAN_HANDLER, JobLogService.CLEAN_HANDLER,
                    "{\"retentionDays\":" + value + "}", 0, 1, "trace-invalid");
            assertTrue(handler.cleanExpiredLogs(context).ok());
            verify(jobLogService).cleanForExecution(context.getLogId(), 30);
        }
    }
}
