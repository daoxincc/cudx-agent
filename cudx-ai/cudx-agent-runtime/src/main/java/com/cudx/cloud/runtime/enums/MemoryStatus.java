package com.cudx.cloud.runtime.enums;

/**
 * 长期记忆条目状态枚举。
 */
public enum MemoryStatus {

    /** 生效活跃状态，可被列表查询与对话召回。 */
    ACTIVE,

    /** 已软删除状态。 */
    DELETED
}
