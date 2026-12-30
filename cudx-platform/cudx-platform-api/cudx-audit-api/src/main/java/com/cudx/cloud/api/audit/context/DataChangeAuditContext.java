package com.cudx.cloud.api.audit.context;

import com.cudx.cloud.common.audit.AuditSqlCaptureContext;

/**
 * 数据变更审计方法级便捷上下文门面（委托至 {@link AuditSqlCaptureContext}）。
 * <p>
 * 用于在 {@code @DataChangeAudit} 方法内部按需动态覆盖变更原因、补充工单号或跳过本次审计上报。
 */
public final class DataChangeAuditContext {

    /** 私有构造器，禁止外部实例化 */
    private DataChangeAuditContext() {
    }

    /**
     * 动态覆盖当前方法的变更原因（例如补充级联删除的子记录数量）。
     *
     * @param reason 新的变更原因
     */
    public static void putReason(String reason) {
        AuditSqlCaptureContext.setReason(reason);
    }

    /**
     * 动态设置关联工单号。
     *
     * @param ticketNo 工单号
     */
    public static void putTicketNo(String ticketNo) {
        AuditSqlCaptureContext.setTicketNo(ticketNo);
    }

    /**
     * 标记跳过本次方法的审计上报（例如幂等提前返回或目标记录不存在）。
     */
    public static void skip() {
        AuditSqlCaptureContext.skip();
    }
}
