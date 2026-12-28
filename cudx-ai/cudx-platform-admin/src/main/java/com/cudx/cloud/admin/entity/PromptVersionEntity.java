package com.cudx.cloud.admin.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cudx.cloud.common.mybatis.handler.PostgresJsonbTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Prompt 不可变版本实体类，对应表 {@code platform_admin.prompt_version}。
 */
@Data
@TableName(value = "platform_admin.prompt_version", autoResultMap = true)
public class PromptVersionEntity {

    /** 版本主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户 ID */
    private String tenantId;
    /** 所属模板 ID */
    private UUID templateId;
    /** 递增版本号（从 1 开始） */
    private Integer versionNo;
    /** 系统提示词内容 */
    private String systemPrompt;
    /** 用户提示词模板（支持 {{variable}} 占位符） */
    private String userPromptTemplate;
    /** 变量定义 Schema JSON 字符串 */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String variablesSchema;
    /** 推荐推理参数 JSON 字符串 */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String modelParams;
    /** 版本变更说明 */
    private String changeLog;
    /** 发布时间（未发布为空） */
    private OffsetDateTime publishedAt;
    /** 创建人用户 ID */
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;
    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
