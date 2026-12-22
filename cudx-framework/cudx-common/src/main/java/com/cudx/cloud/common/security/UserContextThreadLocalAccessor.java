package com.cudx.cloud.common.security;

import io.micrometer.context.ThreadLocalAccessor;

/**
 * {@link UserContextHolder} 的 Micrometer Context Propagation SPI 适配器。
 * <p>
 * 通过 {@code META-INF/services/io.micrometer.context.ThreadLocalAccessor} 自动注册到全局
 * {@code ContextRegistry}，为 Spring {@code @Async}、Project Reactor 反应式流与虚拟线程提供统一上下文传播能力。
 */
public class UserContextThreadLocalAccessor implements ThreadLocalAccessor<UserContext> {

    @Override
    public Object key() {
        return UserContextHolder.CONTEXT_KEY;
    }

    @Override
    public UserContext getValue() {
        return UserContextHolder.get();
    }

    @Override
    public void setValue(UserContext value) {
        UserContextHolder.set(value);
    }

    @Override
    public void setValue() {
        UserContextHolder.clear();
    }
}
