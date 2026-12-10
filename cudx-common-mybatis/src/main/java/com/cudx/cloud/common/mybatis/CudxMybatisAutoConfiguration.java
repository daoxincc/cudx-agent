package com.cudx.cloud.common.mybatis;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.autoconfigure.ConfigurationCustomizer;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.cudx.cloud.common.mybatis.handler.PostgresUuidTypeHandler;
import org.apache.ibatis.logging.slf4j.Slf4jImpl;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

import java.util.UUID;

/**
 * CUDX 统一 MyBatis-Plus 自动装配。
 * <p>
 * 引入 {@code cudx-common-mybatis} 的微服务自动获得：
 * <ul>
 *   <li>PostgreSQL 分页插件（{@link PaginationInnerInterceptor}）</li>
 *   <li>PostgreSQL 原生 {@link UUID} 类型处理器（{@link PostgresUuidTypeHandler}）</li>
 * </ul>
 * 业务微服务只需在启动类标注 {@code @MapperScan("com.cudx.cloud.<module>.**.mapper")} 即可，无需重复编写 {@code MybatisPlusConfig}。
 */
@AutoConfiguration
@ConditionalOnClass(MybatisPlusInterceptor.class)
public class CudxMybatisAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.POSTGRE_SQL));
        return interceptor;
    }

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
}
