package com.cudx.cloud.runtime.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 对话会话实体类，对应表 {@code agent_runtime.chat_session}。
 */
@Data
@TableName("agent_runtime.chat_session")
public class ChatSessionEntity {

    /** 会话主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户 ID */
    private String tenantId;
    /** 归属组织 ID */
    private UUID orgId;
    /** 用户 ID */
    private String userId;
    /** 会话标题 */
    private String title;
    /** 绑定的 Agent 应用 ID */
    private UUID agentAppId;
    /** 绑定的 Agent 版本 ID */
    private UUID agentVersionId;
    /** 绑定的模型定义 ID */
    private UUID modelDefinitionId;
    /** 是否默认开启联网搜索 */
    private Boolean webSearchEnabled;
    /** 中期滚动摘要内容 */
    private String rollingSummary;
    /** 滚动摘要覆盖到的最后一条消息 ID */
    private UUID summaryUntilMsgId;
    /** 是否置顶 */
    @TableField("is_pinned")
    private Boolean pinned;
    /** 置顶时间 */
    private OffsetDateTime pinnedAt;
    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    /** 最近更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
