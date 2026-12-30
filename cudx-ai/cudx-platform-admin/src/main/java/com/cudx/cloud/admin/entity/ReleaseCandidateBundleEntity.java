package com.cudx.cloud.admin.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 不可变候选发布包实体，对应 {@code platform_admin.release_candidate_bundle}（Wave 1 G3）。
 */
@Data
@TableName("platform_admin.release_candidate_bundle")
public class ReleaseCandidateBundleEntity {

    /** 发布包主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户 ID */
    private String tenantId;
    /** 试点业务编码 */
    private String pilotCode;
    /** 发布包递增版本号 */
    private Integer bundleVersion;
    /** 绑定的 Agent 应用 ID */
    private UUID agentAppId;
    /** 绑定的 Agent 应用版本 ID */
    private UUID agentAppVersionId;
    /** 绑定的工作流定义 ID */
    private UUID workflowDefinitionId;
    /** 绑定的工作流版本号 */
    private Integer workflowVersion;
    /** 绑定的模型定义 ID */
    private UUID modelDefinitionId;
    /** 绑定的不可变模型配置快照 ID */
    private UUID modelSnapshotId;
    /** 绑定的模型配置修订号 */
    private Integer modelConfigRevision;
    /** 提示词内容快照 */
    private String promptSnapshot;
    /** 外部动作契约摘要 */
    private String actionContractDigest;
    /** 候选发布包整体指纹摘要 */
    private String bundleFingerprint;
    /** 状态（CANDIDATE / EVAL_PASSED / EVAL_FAILED / ACTIVE / ROLLED_BACK） */
    private String status;
    /** 最近一次评测记录 ID */
    private UUID lastEvalRunId;
    /** 最近一次评测通过率 */
    private Double evalPassRate;
    /** 激活生效时间 */
    private OffsetDateTime activatedAt;
    /** 激活操作人用户 ID */
    private String activatedBy;
    /** 创建人用户 ID */
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;
    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    /** 更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
