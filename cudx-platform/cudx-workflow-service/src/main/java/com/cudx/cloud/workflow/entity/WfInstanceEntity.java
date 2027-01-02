package com.cudx.cloud.workflow.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cudx.cloud.workflow.mapper.typehandler.PgJsonbStringTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 流程实例实体，对应 {@code workflow_center.wf_instance}。
 */
@Data
@TableName(value = "workflow_center.wf_instance", autoResultMap = true)
public class WfInstanceEntity {

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 所属租户 ID */
    private String tenantId;

    /** 所属组织机构 ID */
    private UUID orgId;

    /** 关联的流程定义 ID */
    private UUID definitionId;

    /** 发起时绑定的流程定义版本号 */
    private Integer version;

    /** 流程编码快照 */
    private String flowCode;

    /** 流程名称快照 */
    private String flowName;

    /** 流程实例标题 */
    private String title;

    /** 关联业务单据键 */
    private String bizKey;

    /** 跨 Run 发起幂等请求 ID（租户内唯一） */
    private String requestId;

    /** 发起请求参数摘要（用于幂等重放一致性校验） */
    private String requestDigest;

    /** 流程发起人用户 ID */
    private String starterId;

    /** 流程发起人姓名快照 */
    private String starterName;

    /** 实例状态：RUNNING / WAITING_HUMAN / WAITING_ACTION / COMPLETED / REJECTED / CANCELLED / FAILED */
    private String status;

    /** 当前活跃节点 ID 列表（JSONB 数组） */
    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String currentNodeIds;

    /** 发起表单提交数据（JSONB） */
    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String formData;

    /** 流程运行上下文变量（JSONB） */
    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String variables;

    /** 在途实例冻结的外部依赖版本快照（JSONB） */
    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String frozenDependencies;

    /** 流程异常错误信息 */
    private String errorMessage;

    /** 流程发起时间 */
    private OffsetDateTime startedAt;

    /** 流程结束时间 */
    private OffsetDateTime finishedAt;

    /** 最后更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
