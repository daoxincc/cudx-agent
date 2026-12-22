package com.cudx.cloud.common.config;

import com.cudx.cloud.common.security.UserContextThreadLocalAccessor;
import io.micrometer.context.ContextRegistry;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.task.TaskDecorator;
import org.springframework.core.task.support.ContextPropagatingTaskDecorator;

import java.lang.reflect.Method;

/**
 * 全局跨线程与反应式链路上下文自动传播装配。
 * <p>
 * 负责确保 {@link UserContextThreadLocalAccessor} 已注册至全局 {@link ContextRegistry}，
 * 为 Spring {@code @Async} 注入 {@link ContextPropagatingTaskDecorator}，
 * 并在存在 Project Reactor 时自动开启 {@code Hooks.enableAutomaticContextPropagation()}。
 */
@AutoConfiguration
@ConditionalOnClass(ContextRegistry.class)
public class UserContextPropagationAutoConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(UserContextPropagationAutoConfiguration.class);

    /** 启动阶段确保用户上下文访问器注册并按需开启 Reactor 自动上下文传播。 */
    @PostConstruct
    public void initContextPropagation() {
        ContextRegistry.getInstance().registerThreadLocalAccessor(new UserContextThreadLocalAccessor());
        enableReactorAutoPropagationIfPresent();
    }

    /**
     * 为 Spring 异步任务执行器提供默认上下文透传装饰器（覆盖 {@code @Async} 与自定义 {@code TaskExecutor}）。
     *
     * @return 上下文透传任务装饰器
     */
    @Bean
    @ConditionalOnClass(ContextPropagatingTaskDecorator.class)
    @ConditionalOnMissingBean(TaskDecorator.class)
    public TaskDecorator contextPropagatingTaskDecorator() {
        return new ContextPropagatingTaskDecorator();
    }

    /** 类路径存在 Project Reactor 时反射开启自动上下文传播（避免 {@code cudx-common} 强绑定 Reactor 依赖）。 */
    private void enableReactorAutoPropagationIfPresent() {
        try {
            Class<?> hooksClass = Class.forName("reactor.core.publisher.Hooks");
            Method enableMethod = hooksClass.getMethod("enableAutomaticContextPropagation");
            enableMethod.invoke(null);
            LOG.debug("已自动开启 Reactor 全局上下文传播（含 UserContext 透传）");
        } catch (ClassNotFoundException ex) {
            LOG.debug("当前服务未引入 Reactor，跳过 Reactor 自动上下文传播注册");
        } catch (Exception ex) {
            LOG.warn("开启 Reactor 自动上下文传播失败（不影响显式 UserContextHolder.wrap 透传）: {}", ex.getMessage());
        }
    }
}
