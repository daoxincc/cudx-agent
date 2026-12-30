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

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String tenantId;
    private String pilotCode;
    private Integer bundleVersion;
    private UUID agentAppId;
    private UUID agentAppVersionId;
    private UUID workflowDefinitionId;
    private Integer workflowVersion;
    private UUID modelDefinitionId;
    private UUID modelSnapshotId;
    private Integer modelConfigRevision;
    private String promptSnapshot;
    private String actionContractDigest;
    private String bundleFingerprint;
    /** 状态：CANDIDATE / EVAL_PASSED / EVAL_FAILED / ACTIVE / ROLLED_BACK */
    private String status;
    private UUID lastEvalRunId;
    private Double evalPassRate;
    private OffsetDateTime activatedAt;
    private String activatedBy;
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
