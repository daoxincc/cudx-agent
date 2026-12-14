package com.cudx.cloud.common.mybatis;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.autoconfigure.ConfigurationCustomizer;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.cudx.cloud.common.mybatis.handler.PostgresUuidTypeHandler;
import com.cudx.cloud.common.mybatis.p6spy.CudxP6DataSource;
import com.p6spy.engine.spy.P6DataSource;
import org.apache.ibatis.logging.slf4j.Slf4jImpl;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;

import javax.sql.DataSource;
import java.util.UUID;

/**
 * CUDX 统一 MyBatis-Plus 自动装配。
 * <p>
 * 引入 {@code cudx-common-mybatis} 的微服务自动获得：
 * <ul>
 *   <li>PostgreSQL 分页插件（{@link PaginationInnerInterceptor}）</li>
 *   <li>PostgreSQL 原生 {@link UUID} 类型处理器（{@link PostgresUuidTypeHandler}）</li>
 *   <li>非 {@code prod} 环境自动启用 P6Spy 完整可执行 SQL + 耗时打印（无需改动 JDBC URL，{@code prod} 环境零代理开销）</li>
 * </ul>
 * 业务微服务只需在启动类标注 {@code @MapperScan("com.cudx.cloud.<module>.**.mapper")} 即可，无需重复编写 {@code MybatisPlusConfig}。
 */
@AutoConfiguration
@ConditionalOnClass(MybatisPlusInterceptor.class)
public class CudxMybatisAutoConfiguration {

    /**
     * 注册 MyBatis-Plus 拦截器链并挂载 PostgreSQL 分页插件。
     *
     * @return MyBatis-Plus 拦截器实例
     */
    @Bean
    @ConditionalOnMissingBean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.POSTGRE_SQL));
        return interceptor;
    }

    /**
     * 注册 MyBatis 全局配置定制器：开启下划线转驼峰、默认 Slf4j 日志及 PostgreSQL UUID 类型处理器。
     *
     * @return 配置定制器回调
     */
    @Bean
    @ConditionalOnMissingBean(name = "cudxMybatisConfigurationCustomizer")
    public ConfigurationCustomizer cudxMybatisConfigurationCustomizer() {
        return configuration -> {
            configuration.setMapUnderscoreToCamelCase(true);
            if (configuration.getLogImpl() == null) {
                configuration.setLogImpl(Slf4jImpl.class);
            }
            configuration.getTypeHandlerRegistry()
                    .register(UUID.class, new PostgresUuidTypeHandler());
        };
    }

    /**
     * 非 {@code prod} 环境下自动将数据源包装为 {@link CudxP6DataSource}，通过 P6Spy 打印参数已替换的完整 SQL 与耗时。
     * <p>
     * 可通过配置 {@code cudx.mybatis.p6spy.enabled=false} 在开发环境按需关闭；{@code prod} 环境不装配该 Bean，无性能损耗。
     *
     * @return 数据源后置处理器
     */
    @Bean
    @Profile("!prod")
    @ConditionalOnClass(P6DataSource.class)
    @ConditionalOnProperty(prefix = "cudx.mybatis.p6spy", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static BeanPostProcessor cudxP6SpyDataSourceBeanPostProcessor() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
                if (bean instanceof DataSource dataSource && !(bean instanceof P6DataSource)) {
                    return new CudxP6DataSource(dataSource);
                }
                return bean;
            }
        };
    }
}
