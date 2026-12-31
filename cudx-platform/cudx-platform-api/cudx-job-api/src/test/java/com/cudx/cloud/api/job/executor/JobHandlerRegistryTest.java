package com.cudx.cloud.api.job.executor;

import com.cudx.cloud.api.job.annotation.CudxJob;
import com.cudx.cloud.api.job.model.JobResult;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Scope;
import org.springframework.context.annotation.ScopedProxyMode;
import org.springframework.context.support.GenericApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 处理器注册与执行契约测试。 */
class JobHandlerRegistryTest {

    /** 不支持的返回类型不能静默转换为成功。 */
    @Test
    void rejectsInvalidSignature() {
        class Unsupported {
            /** @return 不受支持的布尔结果 */
            @CudxJob("invalid")
            public boolean run() {
                return false;
            }
        }
        assertThrows(IllegalStateException.class, () -> register(new Unsupported()));
    }

    /**
     * 显式返回执行结果的处理器必须提供结果。
     *
     * @throws Exception 调用处理器失败
     */
    @Test
    void missingResultIsFailure() throws Exception {
        class Missing {
            /** @return 缺失的执行结果 */
            @CudxJob("missing")
            public JobResult run() {
                return null;
            }
        }
        assertFalse(register(new Missing()).get("missing").invoke(null).ok());
    }

    /**
     * 在独立容器中注册测试处理器。
     *
     * @param bean 处理器对象
     * @return 注册表
     */
    private JobHandlerRegistry register(Object bean) {
        try (var context = new GenericApplicationContext()) {
            context.registerBean("handler", Object.class, () -> bean);
            context.refresh();
            var registry = new JobHandlerRegistry();
            registry.setApplicationContext(context);
            registry.afterSingletonsInstantiated();
            return registry;
        }
    }

    /** 供接口代理暴露的处理器。 */
    public interface Worker {
        /** @return 处理结果 */
        String run();
    }

    /**
     * 通过接口代理调用实现类上的任务。
     *
     * @throws Exception 调用处理器失败
     */
    @Test
    void invokesHandlerThroughJdkProxy() throws Exception {
        class WorkerImpl implements Worker {
            @Override
            @CudxJob("proxied")
            public String run() {
                return "执行完成";
            }
        }
        var factory = new ProxyFactory(new WorkerImpl());
        var handler = register(factory.getProxy()).get("proxied");
        assertEquals("执行完成", handler.invoke(null).message());
    }

    /** 泛型接口经过代理后，调用方法的返回类型可能被擦除为 Object。 */
    public interface ResultWorker<T> {
        /** @return 处理器执行结果 */
        T run();
    }

    /** 代理不能将缺失的任务执行结果转换为成功。 */
    @Test
    void missingResultBehindGenericProxyIsFailure() throws Exception {
        class MissingWorker implements ResultWorker<JobResult> {
            /** @return 模拟处理器未返回结果 */
            @Override
            @CudxJob("missingProxy")
            public JobResult run() {
                return null;
            }
        }
        var factory = new ProxyFactory(new MissingWorker());
        var handler = register(factory.getProxy()).get("missingProxy");
        assertFalse(handler.invoke(null).ok());
    }

    /** 每次调用均应由作用域代理创建独立实例。 */
    @Scope(value = "prototype", proxyMode = ScopedProxyMode.TARGET_CLASS)
    public static class ScopedWorker {
        /** 实例标识用于验证代理没有被绕过。 */
        private final String instanceId = java.util.UUID.randomUUID().toString();

        /** @return 当前实例标识 */
        @CudxJob("scoped")
        public String run() {
            return instanceId;
        }
    }

    /**
     * 内部目标对象不能与作用域代理重复注册同一处理器。
     *
     * @throws Exception 调用任务失败
     */
    @Test
    void registersScopedProxyOnce() throws Exception {
        try (var context = new AnnotationConfigApplicationContext(ScopedWorker.class, JobHandlerRegistry.class)) {
            var registry = context.getBean(JobHandlerRegistry.class);
            assertEquals(1, registry.listMeta().size());
            var handler = registry.get("scoped");
            assertNotEquals(handler.invoke(null).message(), handler.invoke(null).message());
        }
    }

    /**
     * 无作用域代理的原型处理器也必须按执行次数从容器获取实例。
     *
     * @throws Exception 调用任务失败
     */
    @Test
    void resolvesUnproxiedPrototypeForEachExecution() throws Exception {
        try (var context = new GenericApplicationContext()) {
            context.registerBean("worker", ScopedWorker.class, definition -> definition.setScope("prototype"));
            context.registerBean(JobHandlerRegistry.class);
            context.refresh();
            var handler = context.getBean(JobHandlerRegistry.class).get("scoped");
            assertNotEquals(handler.invoke(null).message(), handler.invoke(null).message());
        }
    }

    /** 扫描任务时不能强制初始化无关的延迟加载组件。 */
    @Test
    void keepsUnrelatedLazyComponentsUninitialized() {
        try (var context = new GenericApplicationContext()) {
            context.registerBean("unrelated", StringBuilder.class, definition -> definition.setLazyInit(true));
            context.registerBean("worker", ScopedWorker.class, definition -> definition.setLazyInit(true));
            context.registerBean(JobHandlerRegistry.class);
            context.refresh();
            var registry = context.getBean(JobHandlerRegistry.class);
            assertEquals("scoped", registry.listMeta().getFirst().handlerName());
            assertFalse(context.getBeanFactory().containsSingleton("unrelated"));
        }
    }
}
