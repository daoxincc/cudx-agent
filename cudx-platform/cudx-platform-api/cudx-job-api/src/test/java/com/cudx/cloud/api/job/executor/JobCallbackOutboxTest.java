package com.cudx.cloud.api.job.executor;

import com.cudx.cloud.api.job.dto.JobCallbackRequest;
import com.cudx.cloud.api.job.enums.JobHandleStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 验证补偿记录能跨实例重启并在成功后清理。 */
class JobCallbackOutboxTest {
    /** 模拟下游中断、重启恢复与重复扫描。 */
    @Test
    void recoversAfterRestart(@TempDir Path directory) {
        var mapper = JsonMapper.builder().build();
        var request = new JobCallbackRequest(UUID.randomUUID(), JobHandleStatus.SUCCESS, "完成",
                null, OffsetDateTime.now(java.time.ZoneOffset.UTC), 10L);
        try (var first = new JobCallbackOutbox(event -> { throw new IllegalStateException("不可用"); }, mapper, directory)) {
            first.report(request);
            first.replay(System.currentTimeMillis());
        }
        var received = new ArrayList<JobCallbackRequest>();
        try (var second = new JobCallbackOutbox(received::add, mapper, directory)) {
            second.replay(0);
            assertEquals(0, received.size());
            second.replay(Long.MAX_VALUE);
            second.replay(Long.MAX_VALUE);
            assertEquals(List.of(request), received);
        }
    }
}
