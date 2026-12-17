package com.cudx.cloud.api.workflow.enums;

/**
 * 人工审批任务加签模式枚举。
 */
public enum AddSignMode {

    /** 前加签：原任务挂起等待，被加签人审批通过后再回到原审批人。 */
    BEFORE,

    /** 后加签：原审批人通过后，流转至被加签人继续审批。 */
    AFTER
}
