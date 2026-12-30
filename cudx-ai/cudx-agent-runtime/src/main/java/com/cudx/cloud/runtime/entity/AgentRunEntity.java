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

    /** 运行任务主键 ID */
    @TableId(type = IdType.INPUT)
    private String runId;

    /** 租户 ID */
    private String tenantId;

    /** 发起用户 ID */
    private String userId;

    /** 所属会话 ID */
    private UUID sessionId;

    /** 触发本次运行的用户消息 ID */
    private UUID userMsgId;

    /** 本次运行生成的助手消息 ID */
    private UUID assistantMsgId;

    /** 承载该任务的运行节点标识 */
    private String nodeId;

    /** 运行状态（RUNNING / WAITING_APPROVAL / DONE / CANCELLED / ERROR） */
    private String status;

    /** 失败错误信息 */
    private String errorMessage;

    /** 最近一次心跳续租时间 */
    private OffsetDateTime heartbeatAt;

    /** 任务开始时间 */
    private OffsetDateTime startedAt;

    /** 任务结束时间 */
    private OffsetDateTime finishedAt;
}
