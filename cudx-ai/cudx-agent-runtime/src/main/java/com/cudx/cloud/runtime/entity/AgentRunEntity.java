package com.cudx.cloud.runtime.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Agent 流式运行任务实体（对应 {@code agent_runtime.agent_run}）。
 * <p>
 * 用于跨副本归属鉴权、心跳续租、启动扫尾及服务重启后的僵尸任务恢复。
 */
@Data
@TableName("agent_runtime.agent_run")
public class AgentRunEntity {

    @TableId(type = IdType.INPUT)
    private String runId;

    private String tenantId;

    private String userId;

    private UUID sessionId;

    private UUID userMsgId;

    private UUID assistantMsgId;

    private String nodeId;

    private String status;

    private String errorMessage;

    private OffsetDateTime heartbeatAt;

    private OffsetDateTime startedAt;

    private OffsetDateTime finishedAt;
}
