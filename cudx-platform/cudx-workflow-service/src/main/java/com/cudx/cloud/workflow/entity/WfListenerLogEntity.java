package com.cudx.cloud.workflow.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 工作流业务监听器执行审计日志实体。
 */
@Data
@TableName("workflow_center.wf_listener_log")
public class WfListenerLogEntity {

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 所属租户 ID */
    private String tenantId;

    /** 触发事件唯一标识 */
    private String eventId;

    /** 关联的流程实例 ID */
    private UUID instanceId;

    /** 触发监听器的节点 ID */
    private String nodeId;

    /** 触发监听器的节点名称 */
    private String nodeName;

    /** 监听器事件类型 */
    private String eventType;

    /** 目标调用类型：SERVICE / INTEGRATION */
    private String targetType;

    /** 目标微服务名称 */
    private String targetService;

    /** 业务监听器处理器编码 */
    private String handlerCode;

    /** 外部集成端点编码 */
    private String endpointCode;

    /** 执行模式：SYNC / ASYNC */
    private String execMode;

    /** 失败处理策略：IGNORE / FAIL */
    private String failurePolicy;

    /** 执行状态：SUCCESS / FAILED */
    private String status;

    /** 请求载荷内容 */
    private String requestPayload;

    /** 响应载荷内容 */
    private String responsePayload;

    /** 异常错误信息 */
    private String errorMessage;

    /** 执行耗时（毫秒） */
    private Long durationMs;

    /** 已重试次数 */
    private Integer retryCount;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
