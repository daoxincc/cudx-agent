package com.cudx.cloud.workflow.controlledaction;

import com.cudx.cloud.workflow.entity.WfControlledActionEntity;

/**
 * 受控外部动作结果核对扩展点（Wave 1 G2）。
 * <p>
 * 强制契约：普通 HTTP 404、网络超时、连接中断、5xx 响应一律必须映射为 {@link Outcome#UNKNOWN}，
 * 仅在外部业务系统明确返回最终拒绝结论时才可返回 {@link Outcome#CONFIRMED_REJECTED}。
 */
public interface ExternalResultQueryPort {

    /** 外部查证结果四态枚举 */
    enum Outcome {
        /** 外部系统已确认落账生效（必须附带 externalReceiptId） */
        CONFIRMED_EFFECTIVE,
        /** 外部系统明确确认未生效且已最终拒绝 */
        CONFIRMED_REJECTED,
        /** 外部系统已受理但仍在异步处理中 */
        ACCEPTED_PENDING,
        /** 结果未知（含普通 404、超时、5xx 或暂无法核实），绝不可直接判定为拒绝 */
        UNKNOWN
    }

    /**
     * 外部核对结果载体。
     *
     * @param outcome           四态结论
     * @param externalReceiptId 外部回执号（{@code CONFIRMED_EFFECTIVE} 时必填）
     * @param message           外部返回说明或失败详情
     */
    record QueryResult(
            Outcome outcome,
            String externalReceiptId,
            String message
    ) {
        public static QueryResult confirmedEffective(String receiptId, String message) {
            return new QueryResult(Outcome.CONFIRMED_EFFECTIVE, receiptId, message);
        }

        public static QueryResult confirmedRejected(String message) {
            return new QueryResult(Outcome.CONFIRMED_REJECTED, null, message);
        }

        public static QueryResult acceptedPending(String message) {
            return new QueryResult(Outcome.ACCEPTED_PENDING, null, message);
        }

        public static QueryResult unknown(String message) {
            return new QueryResult(Outcome.UNKNOWN, null, message);
        }
    }

    /** 默认占位实现：未接入真实外部系统查证接口时一律保守返回 UNKNOWN */
    ExternalResultQueryPort DEFAULT_UNKNOWN = action -> QueryResult.unknown("外部结果核对接口尚未接入，请移交人工对账");

    /**
     * 按稳定 {@code action.getId()} 向外部系统核对动作真实落账结果。
     *
     * @param action 受控动作记录
     * @return 外部查证结果
     */
    QueryResult queryResult(WfControlledActionEntity action);
}
