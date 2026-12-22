package com.cudx.cloud.common.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@link UserContextHolder} 跨线程 / 虚拟线程上下文自动传播单元测试。
 */
class UserContextPropagationTest {

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    void shouldPropagateUserContextAcrossVirtualThreadAndCleanUpAfterward() throws Exception {
        UserContext caller = new UserContext("u-100", "alice", "tenant-a", Set.of("USER"), Set.of("kb:read"), true);
        UserContextHolder.set(caller);

        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            String observedTenant = CompletableFuture.supplyAsync(
                    UserContextHolder.wrapSupplier(() -> {
                        UserContext ctx = UserContextHolder.get();
                        return ctx != null ? ctx.tenantId() : null;
                    }),
                    executor
            ).get();
            assertEquals("tenant-a", observedTenant);

            // 验证复用同一工作线程执行普通任务时上下文已彻底清理，无串号残留
            UserContext residual = CompletableFuture.supplyAsync(UserContextHolder::get, executor).get();
            assertNull(residual);
        }
    }

    @Test
    void shouldPropagateUserContextViaWrappedExecutor() throws Exception {
        UserContext caller = new UserContext("u-200", "bob", "tenant-b", Set.of("ADMIN"), Set.of("kb:manage"), true);
        UserContextHolder.set(caller);

        AtomicReference<String> observedUser = new AtomicReference<>();
        try (ExecutorService wrapped = UserContextHolder.wrapExecutor(
                Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("test-ctx-vt-", 0).factory()))) {
            wrapped.submit(() -> {
                UserContext ctx = UserContextHolder.get();
                if (ctx != null) {
                    observedUser.set(ctx.username() + "@" + ctx.tenantId());
                }
            }).get();
        }
        assertEquals("bob@tenant-b", observedUser.get());
    }

    @Test
    void shouldRestorePreviousContextAfterRunWith() {
        UserContext outer = new UserContext("u-outer", "outer", "t-1", Set.of(), Set.of(), true);
        UserContext inner = new UserContext("u-inner", "inner", "t-2", Set.of(), Set.of(), true);
        UserContextHolder.set(outer);

        String innerId = UserContextHolder.runWith(inner, () -> {
            UserContext cur = UserContextHolder.get();
            assertNotNull(cur);
            return cur.userId();
        });

        assertEquals("u-inner", innerId);
        assertEquals("u-outer", UserContextHolder.get().userId());
    }
}
