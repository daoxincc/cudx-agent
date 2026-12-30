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

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String tenantId;
    private UUID bundleId;
    private String bundleFingerprint;
    private Integer totalCases;
    private Integer passedCases;
    private Double passRate;
    private Double threshold;
    private Boolean passed;
    private String detailJson;
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
