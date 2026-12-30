package com.cudx.cloud.common.audit;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/**
 * 基于线程栈的 SQL 数据变更审计采集上下文（位于 {@code cudx-common}，用于解耦 AOP 切面与 MyBatis 拦截器）。
 * <p>
 * 工作流：
 * <ol>
 *     <li>AOP 切面在进入 {@code @DataChangeAudit} 方法前调用 {@link #push(String, boolean)} 开启采集会话；</li>
 *     <li>底层 MyBatis 拦截器仅在 {@link #isActive()} 为 {@code true} 时才解析并记录 SQL 变更（未标注解的方法零开销跳过）；</li>
 *     <li>方法执行完成后，AOP 切面读取会话中的 {@link CapturedSqlChange} 列表并在事务提交后异步上报至审计中心，随后在 {@code finally} 中 {@link #pop()}。</li>
 * </ol>
 */
public final class AuditSqlCaptureContext {

    private static final ThreadLocal<Deque<CaptureSession>> STACK = ThreadLocal.withInitial(ArrayDeque::new);

    /** 私有构造器，禁止外部实例化 */
    private AuditSqlCaptureContext() {
    }

    /**
     * 推入新的审计采集会话栈帧。
     *
     * @param reason   变更原因说明
     * @param snapshot 是否采集变更前/后行快照
     * @return 新建的采集会话
     */
    public static CaptureSession push(String reason, boolean snapshot) {
        CaptureSession session = new CaptureSession(reason, snapshot);
        STACK.get().push(session);
        return session;
    }

    /**
     * 弹出当前采集会话栈帧，栈空时清理 {@link ThreadLocal} 防止内存泄漏。
     */
    public static void pop() {
        Deque<CaptureSession> deque = STACK.get();
        if (!deque.isEmpty()) {
            deque.pop();
        }
        if (deque.isEmpty()) {
            STACK.remove();
        }
    }

    /**
     * 判断当前线程是否处于激活的数据变更审计采集会话中。
     *
     * @return 激活且未被跳过时返回 {@code true}
     */
    public static boolean isActive() {
        CaptureSession session = current();
        return session != null && !session.isSkipped();
    }

    /**
     * 获取当前栈顶采集会话。
     *
     * @return 当前采集会话，未激活时返回 {@code null}
     */
    public static CaptureSession current() {
        Deque<CaptureSession> deque = STACK.get();
        return deque.isEmpty() ? null : deque.peek();
    }

    /**
     * 拦截器向当前会话追加一条采集到的 SQL 变更记录。
     *
     * @param change 采集到的单条 SQL 变更
     */
    public static void addChange(CapturedSqlChange change) {
        CaptureSession session = current();
        if (session != null && !session.isSkipped() && change != null) {
            session.getChanges().add(change);
        }
    }

    /**
     * 动态覆盖当前会话的变更原因（例如删除组织机构时补充级联删除的子机构数量）。
     *
     * @param reason 新的变更原因
     */
    public static void setReason(String reason) {
        CaptureSession session = current();
        if (session != null && reason != null && !reason.isBlank()) {
            session.setReason(reason);
        }
    }

    /**
     * 动态设置关联工单号。
     *
     * @param ticketNo 工单号
     */
    public static void setTicketNo(String ticketNo) {
        CaptureSession session = current();
        if (session != null) {
            session.setTicketNo(ticketNo);
        }
    }

    /**
     * 标记跳过本次方法的审计上报。
     */
    public static void skip() {
        CaptureSession session = current();
        if (session != null) {
            session.setSkipped(true);
        }
    }

    /**
     * 单条被 MyBatis 拦截器捕获的 SQL 数据变更记录。
     *
     * @param bizTable     目标业务表名（自动从 SQL 提取）
     * @param action       操作类型（CREATE / UPDATE / DELETE）
     * @param bizId        自动提取的业务主键 ID（可能为 {@code null}）
     * @param executedSql  敏感值已脱敏的完整可执行 SQL
     * @param affectedRows SQL 影响行数
     * @param beforeData   可选变更前快照（仅 {@code snapshot = true} 时采集）
     * @param afterData    可选变更后快照（仅 {@code snapshot = true} 时采集）
     */
    public record CapturedSqlChange(
            String bizTable,
            String action,
            String bizId,
            String executedSql,
            Integer affectedRows,
            Map<String, Object> beforeData,
            Map<String, Object> afterData
    ) {
    }

    /**
     * 单次 {@code @DataChangeAudit} 方法调用的采集会话。
     */
    public static final class CaptureSession {

        private String reason;
        private String ticketNo;
        private final boolean snapshot;
        private boolean skipped;
        private final List<CapturedSqlChange> changes = new ArrayList<>();

        /**
         * 构造采集会话。
         *
         * @param reason   变更原因
         * @param snapshot 是否开启变更前后行快照采集
         */
        public CaptureSession(String reason, boolean snapshot) {
            this.reason = reason;
            this.snapshot = snapshot;
        }

        /** 获取变更原因。 */
        public String getReason() {
            return reason;
        }

        /** 设置变更原因。 */
        public void setReason(String reason) {
            this.reason = reason;
        }

        /** 获取工单号。 */
        public String getTicketNo() {
            return ticketNo;
        }

        /** 设置工单号。 */
        public void setTicketNo(String ticketNo) {
            this.ticketNo = ticketNo;
        }

        /** 判断是否开启变更前后行快照采集。 */
        public boolean isSnapshot() {
            return snapshot;
        }

        /** 判断是否跳过本次上报。 */
        public boolean isSkipped() {
            return skipped;
        }

        /** 设置跳过标记。 */
        public void setSkipped(boolean skipped) {
            this.skipped = skipped;
        }

        /** 获取本次方法执行期间采集到的全部 SQL 变更记录。 */
        public List<CapturedSqlChange> getChanges() {
            return changes;
        }
    }
}
