package com.cudx.cloud.api.audit.aspect;

import com.cudx.cloud.api.audit.AuditReporter;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.common.audit.AuditSqlCaptureContext;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Locale;

/**
 * 数据变更审计 Spring AOP 环绕切面（与 {@code AuditSqlCaptureInterceptor} 双层联动）。
 * <p>
 * 仅在标注 {@link DataChangeAudit} 的方法执行期间打开 {@link AuditSqlCaptureContext} 采集会话，
 * 方法成功返回后（若处于事务中则待事务 {@code afterCommit} 提交后）将底层 MyBatis 拦截器采集到的
 * 表名、操作类型、主键、脱敏 SQL、影响行数及可选行快照统一异步上报至 {@code cudx-audit-service}。
 */
@Slf4j
@Aspect
@Order(Ordered.LOWEST_PRECEDENCE - 10)
public class DataChangeAuditAspect {

    private final AuditReporter auditReporter;
    private final String defaultModule;

    /**
     * 构造数据变更审计切面。
     *
     * @param auditReporter   统一异步审计上报器
     * @param applicationName 当前微服务名（用于自动推导默认 {@code bizModule}）
     */
    public DataChangeAuditAspect(AuditReporter auditReporter, String applicationName) {
        this.auditReporter = auditReporter;
        this.defaultModule = resolveDefaultModule(applicationName);
    }

    /**
     * 环绕拦截标注了 {@link DataChangeAudit} 的业务方法。
     *
     * @param pjp        切点连接点
     * @param annotation 数据变更审计注解
     * @return 原方法返回值
     * @throws Throwable 原方法抛出的异常原样透传
     */
    @Around("@annotation(annotation)")
    public Object around(ProceedingJoinPoint pjp, DataChangeAudit annotation) throws Throwable {
        AuditSqlCaptureContext.CaptureSession session = AuditSqlCaptureContext.push(
                annotation.value(),
                annotation.snapshot()
        );
        if (hasText(annotation.ticketNo())) {
            session.setTicketNo(annotation.ticketNo());
        }

        try {
            Object result = pjp.proceed();
            try {
                if (session.isSkipped() || session.getChanges().isEmpty()) {
                    return result;
                }
                String module = hasText(annotation.module()) ? annotation.module().trim() : defaultModule;
                String reason = hasText(session.getReason()) ? session.getReason() : null;
                String ticketNo = hasText(session.getTicketNo()) ? session.getTicketNo() : null;

                List<AuditReporter.DataChangeCommand> commands = session.getChanges().stream()
                        .map(change -> new AuditReporter.DataChangeCommand(
                                module,
                                change.bizTable(),
                                change.bizId(),
                                change.action(),
                                change.beforeData(),
                                change.afterData(),
                                change.executedSql(),
                                change.affectedRows(),
                                reason,
                                ticketNo
                        ))
                        .toList();
                dispatchAll(commands);
            } catch (Exception ex) {
                log.warn("分发 @DataChangeAudit 数据变更审计事件失败：{}", ex.getMessage());
            }
            return result;
        } finally {
            AuditSqlCaptureContext.pop();
        }
    }

    /**
     * 若当前处于活跃 Spring 事务中则挂载至 {@code afterCommit} 后异步上报，防止回滚产生幽灵日志。
     *
     * @param commands 待上报的数据变更审计命令列表
     */
    private void dispatchAll(List<AuditReporter.DataChangeCommand> commands) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    for (AuditReporter.DataChangeCommand cmd : commands) {
                        auditReporter.recordDataChange(cmd);
                    }
                }
            });
            return;
        }
        for (AuditReporter.DataChangeCommand cmd : commands) {
            auditReporter.recordDataChange(cmd);
        }
    }

    /**
     * 从微服务应用名自动推导业务模块名（如 {@code cudx-system-service} → {@code system}，
     * {@code cudx-platform-admin} → {@code platform}）。
     *
     * @param applicationName 微服务应用名
     * @return 推导出的默认业务模块名
     */
    private static String resolveDefaultModule(String applicationName) {
        if (!hasText(applicationName)) {
            return "default";
        }
        String name = applicationName.trim().toLowerCase(Locale.ROOT);
        if (name.startsWith("cudx-")) {
            name = name.substring("cudx-".length());
        }
        if (name.endsWith("-service")) {
            name = name.substring(0, name.length() - "-service".length());
        } else if (name.endsWith("-admin")) {
            name = name.substring(0, name.length() - "-admin".length());
        }
        return name.isBlank() ? "default" : name;
    }

    /**
     * 判断字符串是否非空且包含非空白字符。
     *
     * @param value 待判断字符串
     * @return 包含有效文本返回 {@code true}
     */
    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
