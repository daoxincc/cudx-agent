package com.cudx.cloud.api.workflow.listener;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明平台内部业务微服务的工作流事件监听器。
 * <p>
 * 标注在实现 {@link WorkflowEventListener} 的 Spring Bean 上后，服务会自动向工作流设计器暴露该处理器元数据，
 * 供审批节点、开始/结束节点直接下拉选择联动。
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface WorkflowListener {

    /** 监听器唯一编码（同服务内唯一，如 {@code order.status.sync}） */
    String code();

    /** 监听器中文名称（展示在流程设计器下拉列表中） */
    String name();

    /** 功能说明（选填） */
    String description() default "";
}
