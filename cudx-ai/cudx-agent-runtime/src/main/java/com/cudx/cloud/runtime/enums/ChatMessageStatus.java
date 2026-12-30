package com.cudx.cloud.runtime.enums;

/**
 * 会话聊天消息状态枚举。
 */
public enum ChatMessageStatus {

    /** 正在流式生成中。 */
    STREAMING,

    /** 已正常生成完成。 */
    DONE,

    /** 已被用户主动中止。 */
    CANCELLED,

    /** 生成过程发生异常或超时终止。 */
    ERROR
}
