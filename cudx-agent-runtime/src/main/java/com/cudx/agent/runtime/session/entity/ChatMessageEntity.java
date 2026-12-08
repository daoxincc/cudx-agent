package com.cudx.agent.runtime.session.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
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
    /** 消息状态（STREAMING / DONE / CANCELLED / ERROR） */
    private String status;
    /** 创建时间 */
    private OffsetDateTime createdAt;
}
