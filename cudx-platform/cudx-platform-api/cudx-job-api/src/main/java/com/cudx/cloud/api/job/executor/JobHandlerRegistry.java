package com.cudx.cloud.api.job.executor;

import com.cudx.cloud.api.job.annotation.CudxJob;
import com.cudx.cloud.api.job.dto.JobHandlerMeta;
import com.cudx.cloud.api.job.model.JobContext;
import com.cudx.cloud.api.job.model.JobResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.scope.ScopedProxyUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.StringUtils;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@link CudxJob} 任务处理器注册表。
 * <p>
 * 在所有单例 Bean 初始化完成后自动扫描容器内标注了 {@link CudxJob} 的公有方法并缓存调用元数据。
 */
public class JobHandlerRegistry implements ApplicationContextAware, SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(JobHandlerRegistry.class);

    private ApplicationContext applicationContext;
    private final Map<String, RegisteredJobHandler> handlers = new ConcurrentHashMap<>();

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        this.applicationContext = applicationContext;
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (applicationContext == null) {
            return;
        }
        String[] beanNames = applicationContext.getBeanDefinitionNames();
        for (String beanName : beanNames) {
            // 作用域代理和内部目标共享处理器注解，仅注册代理以保留作用域语义。
            if (ScopedProxyUtils.isScopedTarget(beanName)) {
                continue;
            }
            Object bean;
            try {
                if (isUnrelatedDefinition(beanName)) {
                    continue;
                }
                bean = applicationContext.getBean(beanName);
            } catch (Exception | LinkageError ex) {
                log.debug("因获取 Bean 失败跳过扫描 '{}' 上的 @CudxJob 注解：{}", beanName, ex.getMessage());
                continue;
            }
            Class<?> targetClass = AopUtils.getTargetClass(bean);
            Map<Method, CudxJob> annotatedMethods;
            try {
                annotatedMethods = findHandlers(targetClass);
            } catch (LinkageError | RuntimeException ex) {
                log.debug("跳过内省 Bean '{}'（{}）上的 @CudxJob 方法：{}",
                        beanName, targetClass.getName(), ex.getMessage());
                continue;
            }
            if (annotatedMethods.isEmpty()) {
                continue;
            }
            for (Map.Entry<Method, CudxJob> entry : annotatedMethods.entrySet()) {
                registerMethod(beanName, bean, entry.getKey(), entry.getValue());
            }
        }
        if (!handlers.isEmpty()) {
            log.info("已注册 {} 个 @CudxJob 定时任务处理器：{}", handlers.size(), handlers.keySet());
        }
    }

    /**
     * 对尚未创建且由具体类直接构造的组件，先查注解，避免扫描触发无关的延迟初始化。
     *
     * @param beanName 容器组件名称
     * @return 确认不包含任务处理器时返回真
     */
    private boolean isUnrelatedDefinition(String beanName) {
        if (!(applicationContext instanceof ConfigurableApplicationContext context)) {
            return false;
        }
        var factory = context.getBeanFactory();
        if (factory.containsSingleton(beanName)) {
            return false;
        }
        // 工厂和自定义供应器的实际类型可能比声明类型更具体，保留实例检查。
        if (!(factory.getMergedBeanDefinition(beanName) instanceof AbstractBeanDefinition definition)
                || definition.getFactoryMethodName() != null || definition.getInstanceSupplier() != null
                || !definition.hasBeanClass()) {
            return false;
        }
        Class<?> type = definition.getBeanClass();
        return !FactoryBean.class.isAssignableFrom(type) && findHandlers(type).isEmpty();
    }

    /**
     * 查找类及其接口声明的任务处理器。
     *
     * @param type 待扫描的组件类型
     * @return 处理器方法及其任务注解
     */
    private Map<Method, CudxJob> findHandlers(Class<?> type) {
        return MethodIntrospector.selectMethods(type, (MethodIntrospector.MetadataLookup<CudxJob>) method ->
                AnnotatedElementUtils.findMergedAnnotation(method, CudxJob.class));
    }

    /**
     * 校验标注 {@link CudxJob} 的方法签名并登记至本地处理器注册表（禁止重名冲突）。
     *
     * @param beanName    容器中的处理器名称
     * @param bean        Spring Bean 实例
     * @param method      处理器方法
     * @param annotation  定时任务注解元数据
     */
    private void registerMethod(String beanName, Object bean, Method method, CudxJob annotation) {
        Class<?> targetClass = AopUtils.getTargetClass(bean);
        String name = annotation.value() != null ? annotation.value().trim() : "";
        if (!StringUtils.hasText(name)) {
            throw new IllegalStateException("@CudxJob value must not be blank on "
                    + targetClass.getName() + "#" + method.getName());
        }
        // 在注册时拒绝无法按注解契约执行的方法，避免错误结果被视作成功。
        Class<?> resultType = method.getReturnType();
        if (!Modifier.isPublic(method.getModifiers())
                || (resultType != void.class && resultType != String.class && resultType != JobResult.class)) {
            throw new IllegalStateException("@CudxJob 必须标注在返回 JobResult、String 或 void 的公有方法上："
                    + targetClass.getName() + "#" + method.getName());
        }
        Class<?>[] paramTypes = method.getParameterTypes();
        if (paramTypes.length > 1 || (paramTypes.length == 1 && paramTypes[0] != JobContext.class)) {
            throw new IllegalStateException("@CudxJob method must have 0 parameter or 1 JobContext parameter: "
                    + targetClass.getName() + "#" + method.getName());
        }
        // 接口代理无法直接调用实现类的 Method，必须通过代理暴露的方法保留切面。
        Method invocable = AopUtils.selectInvocableMethod(method, bean.getClass());
        invocable.setAccessible(true);
        // 非单例处理器只保留容器引用，避免不同执行共享同一个有状态实例。
        Object target = applicationContext.isSingleton(beanName) ? bean : new ScopedBean(applicationContext, beanName);
        RegisteredJobHandler existing = handlers.putIfAbsent(
                name,
                new RegisteredJobHandler(name, annotation.description(), target, targetClass.getName(), invocable, paramTypes.length == 1)
        );
        if (existing != null) {
            throw new IllegalStateException("Duplicate @CudxJob handler name '" + name + "' found in "
                    + existing.beanClass() + " and " + targetClass.getName());
        }
    }

    /**
     * 按处理器名称查找已注册的处理器。
     *
     * @param handlerName 处理器名称
     * @return 已注册处理器，未找到返回 {@code null}
     */
    public RegisteredJobHandler get(String handlerName) {
        return handlerName != null ? handlers.get(handlerName.trim()) : null;
    }

    /**
     * 获取当前微服务已注册的所有处理器元数据清单。
     *
     * @return 按名称升序排列的元数据列表
     */
    public List<JobHandlerMeta> listMeta() {
        return handlers.values().stream()
                .map(h -> new JobHandlerMeta(h.handlerName(), h.description(), h.beanClass(), h.method().getName()))
                .sorted(Comparator.comparing(JobHandlerMeta::handlerName))
                .toList();
    }

    /**
     * 非单例处理器的容器定位信息。
     *
     * @param context 管理处理器的容器
     * @param name 处理器在容器中的名称
     */
    private record ScopedBean(ApplicationContext context, String name) {
    }

    /**
     * 已注册的任务处理器包装记录。
     */
    public record RegisteredJobHandler(
            String handlerName,
            String description,
            Object bean,
            String beanClass,
            Method method,
            boolean acceptsContext
    ) {
        /**
         * 反射执行目标处理器方法，并将返回值统一转换为 {@link JobResult}。
         *
         * @param context 执行上下文
         * @return 标准化执行结果
         * @throws Exception 业务方法抛出的底层异常
         */
        public JobResult invoke(JobContext context) throws Exception {
            Object instance = bean instanceof ScopedBean scoped ? scoped.context().getBean(scoped.name()) : bean;
            Object rawResult;
            try {
                rawResult = acceptsContext ? method.invoke(instance, context) : method.invoke(instance);
            } catch (InvocationTargetException ex) {
                Throwable target = ex.getTargetException();
                if (target instanceof Exception e) {
                    throw e;
                }
                if (target instanceof Error err) {
                    throw err;
                }
                throw new RuntimeException(target);
            }
            if (rawResult instanceof JobResult jr) {
                return jr;
            }
            if (rawResult instanceof String str) {
                return JobResult.success(str);
            }
            // 代理接口可能将泛型返回值擦除为 Object，按实现方法的声明判断空结果。
            Method targetMethod = AopUtils.getMostSpecificMethod(method, AopUtils.getTargetClass(instance));
            if (targetMethod.getReturnType() == JobResult.class) {
                return JobResult.fail("处理器未返回任务执行结果");
            }
            return JobResult.success();
        }
    }
}
