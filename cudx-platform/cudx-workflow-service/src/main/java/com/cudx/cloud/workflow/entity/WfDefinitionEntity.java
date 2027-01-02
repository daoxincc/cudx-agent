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
 * 流程定义主表实体，对应 {@code workflow_center.wf_definition}。
 */
@Data
@TableName(value = "workflow_center.wf_definition", autoResultMap = true)
public class WfDefinitionEntity {

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 所属租户 ID */
    private String tenantId;

    /** 所属组织机构 ID */
    private UUID orgId;

    /** 成本归属组织机构 ID */
    private UUID costOrgId;

    /** 流程编码（租户内唯一） */
    private String flowCode;

    /** 流程名称 */
    private String flowName;

    /** 流程分类：APPROVAL / AI_PIPELINE / HYBRID */
    private String category;

    /** 流程展示图标标识 */
    private String icon;

    /** 流程描述说明 */
    private String description;

    /** 当前最新版本号 */
    private Integer currentVersion;

    /** 草稿态 DAG 流程图定义（JSONB） */
    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String draftGraph;

    /** 草稿态发起表单结构定义（JSONB） */
    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String draftForm;

    /** 流程状态：DRAFT / PUBLISHED / DISABLED */
    private String status;

    /** 创建人 */
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    /** 最后更新人 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private String updatedBy;

    /** 最后更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;

    /** 逻辑删除标志 */
    private Boolean deleted;
}
