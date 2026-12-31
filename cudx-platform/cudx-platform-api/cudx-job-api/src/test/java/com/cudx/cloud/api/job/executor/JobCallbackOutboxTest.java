package com.cudx.cloud.api.job.executor;

import com.cudx.cloud.api.job.dto.JobCallbackRequest;
import com.cudx.cloud.api.job.enums.JobHandleStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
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

    /**
     * 损坏或缺少请求的文件应保留并隔离，不能反复重试或向下游发送空请求。
     *
     * @param directory 补偿目录
     * @throws IOException 读写测试文件失败
     */
    @Test
    void isolatesCorruptEntries(@TempDir Path directory) throws IOException {
        var received = new ArrayList<JobCallbackRequest>();
        var mapper = JsonMapper.builder().build();
        try (var outbox = new JobCallbackOutbox(received::add, mapper, directory)) {
            for (String data : List.of("{", "null", "{}")) {
                String name = UUID.randomUUID() + "-SUCCESS.json";
                Files.writeString(directory.resolve(name), data);
                outbox.replay(System.currentTimeMillis());
                assertEquals(data, Files.readString(directory.resolve(name + ".invalid")));
            }
            outbox.replay(System.currentTimeMillis());
            assertEquals(List.of(), received);
        }
    }
}
