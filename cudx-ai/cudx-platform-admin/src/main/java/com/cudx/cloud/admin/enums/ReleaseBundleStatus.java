package com.cudx.cloud.admin.enums;

/**
 * 不可变候选发布包生命周期状态枚举。
 */
public enum ReleaseBundleStatus {

    /** 候选草稿态（刚创建，尚未完成门禁评测）。 */
    CANDIDATE,

    /** 已通过发布门禁评测，待激活生效。 */
    EVAL_PASSED,

    /** 未通过发布门禁评测。 */
    EVAL_FAILED,

    /** 当前试点唯一生效状态。 */
    ACTIVE,

    /** 已被新版本或回退操作替换下线。 */
    ROLLED_BACK
}
