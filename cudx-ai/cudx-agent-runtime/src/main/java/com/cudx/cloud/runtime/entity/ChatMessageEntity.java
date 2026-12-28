package com.cudx.cloud.runtime.entity;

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
 * 对话消息实体类，对应表 {@code agent_runtime.chat_message}。
 */
@Data
@TableName("agent_runtime.chat_message")
public class ChatMessageEntity {

    /** 消息主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 所属会话 ID */
    private UUID sessionId;
    /** 角色（USER / ASSISTANT / TOOL / SYSTEM） */
    private String role;
    /** 正文内容 */
    private String content;
    /** 深度思考过程 */
    private String thinkingContent;
    /** 本条消息输入 Token 数 */
    private Long promptTokens;
    /** 本条消息输出 Token 数 */
    private Long completionTokens;
    /** 本条消息缓存命中 Token 数 */
    private Long cachedTokens;
    /** 消息状态（STREAMING / DONE / CANCELLED / ERROR） */
    private String status;
    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
