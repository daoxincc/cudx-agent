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
 * 首版发布门禁评测记录实体，对应 {@code platform_admin.eval_run}（Wave 1 G3）。
 */
@Data
@TableName("platform_admin.eval_run")
public class EvalRunEntity {

    /** 评测记录主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户 ID */
    private String tenantId;
    /** 关联候选发布包 ID */
    private UUID bundleId;
    /** 候选发布包指纹摘要 */
    private String bundleFingerprint;
    /** 评测总用例数 */
    private Integer totalCases;
    /** 评测通过用例数 */
    private Integer passedCases;
    /** 评测通过率 */
    private Double passRate;
    /** 门禁通过阈值 */
    private Double threshold;
    /** 是否通过发布门禁 */
    private Boolean passed;
    /** 评测明细结果 JSON 字符串 */
    private String detailJson;
    /** 创建人用户 ID */
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;
    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
