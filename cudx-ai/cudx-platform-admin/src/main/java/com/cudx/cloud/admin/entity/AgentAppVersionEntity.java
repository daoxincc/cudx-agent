package com.cudx.cloud.admin.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cudx.cloud.common.mybatis.handler.PostgresJsonbTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Agent 应用版本快照实体类，对应表 {@code platform_admin.agent_app_version}。
 */
@Data
@TableName(value = "platform_admin.agent_app_version", autoResultMap = true)
public class AgentAppVersionEntity {

    /** 版本主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户 ID */
    private String tenantId;
    /** 所属应用 ID */
    private UUID appId;
    /** 版本号（草稿固定为 0，发布版本从 1 递增） */
    private Integer versionNo;
    /** 是否为草稿版本 */
    @TableField("is_draft")
    private Boolean draft;
    /** 绑定的模型定义 ID */
    private UUID modelDefinitionId;
    /** 绑定的 Prompt 版本 ID */
    private UUID promptVersionId;
    /** 系统提示词覆盖文本 */
    private String systemPromptOverride;
    /** 绑定的工具 ID 列表 JSON */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String toolIds;
    /** 绑定的 MCP 服务端 ID 列表 JSON */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String mcpServerIds;
    /** 绑定的技能名称列表 JSON */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String skillNames;
    /** 绑定的知识库 ID 列表 JSON */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String kbIds;
    /** 记忆配置 JSON */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String memoryConfig;
    /** 护栏与联网策略配置 JSON */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String guardrailConfig;
    /** Graph 编排 DSL JSON */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String graphDsl;
    /** 开场白文案 */
    private String openingStatement;
    /** 推荐开场问题列表 JSON */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String suggestedQuestions;
    /** 发布时间 */
    private OffsetDateTime publishedAt;
    /** 创建人用户 ID */
    private String createdBy;
    /** 创建时间 */
    private OffsetDateTime createdAt;
    /** 更新时间 */
    private OffsetDateTime updatedAt;
}
