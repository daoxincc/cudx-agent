package com.cudx.cloud.workflow.controlledaction;

import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfOutboxEventEntity;

import java.util.Map;

/**
 * 受控外部动作确认生效后的本地业务回写扩展点（Wave 1 G2）。
 * <p>
 * 由 {@link WorkflowControlledActionCoordinator} 在与 {@code wf_action_writeback_ledger} 同一数据库事务内触发，
 * 仅在防重账本首次插入成功时执行一次，保证“外部确认生效 → 本地业务回写 → 流程续跑”的幂等一致性。
 */
public interface ControlledActionWritebackHandler {

    /**
     * 执行本地业务状态/订单变更结果回写，并返回需要并入流程上下文的业务回写结果摘要。
     *
     * @param action 已确认外部生效的受控动作记录
     * @param event  关联的 Outbox 回写事件
     * @return 本地业务回写结果摘要（将写入流程节点输出与上下文变量）
     */
    Map<String, Object> applyBusinessWriteback(WfControlledActionEntity action, WfOutboxEventEntity event);
}
