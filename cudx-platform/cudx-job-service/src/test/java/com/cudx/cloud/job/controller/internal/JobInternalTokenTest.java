package com.cudx.cloud.job.controller.internal;

import com.cudx.cloud.api.job.config.CudxJobExecutorProperties;
import com.cudx.cloud.api.job.dto.JobCallbackRequest;
import com.cudx.cloud.api.job.enums.JobHandleStatus;
import com.cudx.cloud.api.job.executor.CudxJobExecutorController;
import com.cudx.cloud.api.job.executor.JobExecutionEngine;
import com.cudx.cloud.api.job.executor.JobHandlerRegistry;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.job.service.JobLogService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** 调度回调与执行器端点必须使用同一套非空令牌校验规则。 */
class JobInternalTokenTest {

    private final CudxJobExecutorProperties properties = new CudxJobExecutorProperties();
    private final JobLogService logs = mock(JobLogService.class);
    private final JobHandlerRegistry registry = mock(JobHandlerRegistry.class);
    private final JobInternalController callback = new JobInternalController(logs, properties);
    private final CudxJobExecutorController executor = new CudxJobExecutorController(
            mock(JobExecutionEngine.class), registry, properties);
    private final JobCallbackRequest request = new JobCallbackRequest(
            UuidV7Util.nextId(), JobHandleStatus.SUCCESS, "完成", null, null, null);

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "different"})
    void rejectMissingOrMismatchedConfiguration(String configured) {
        properties.setAccessToken(configured);
        assertThrows(BusinessException.class, () -> callback.callback("test", request));
        assertThrows(BusinessException.class, () -> executor.listHandlers("test"));
        verifyNoInteractions(logs, registry);
    }

    @Test
    void acceptsMatchingNonBlankToken() {
        properties.setAccessToken("test");
        callback.callback("test", request);
        executor.listHandlers("test");
        verify(logs).handleCallback(request);
        verify(registry).listMeta();
    }
}
