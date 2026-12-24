package com.cudx.cloud.export.config;

import com.cudx.cloud.export.core.ExcelExporter;
import com.cudx.cloud.export.core.PoiExcelExporter;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * CUDX Excel (XLSX) 数据导出 Spring Boot 自动装配类。
 */
@AutoConfiguration
@EnableConfigurationProperties(CudxExportProperties.class)
@ConditionalOnProperty(prefix = "cudx.export", name = "enabled", havingValue = "true", matchIfMissing = true)
public class CudxExportAutoConfiguration {

    /**
     * 注册默认的 Apache POI 流式 Excel 导出器实现。
     *
     * @param properties 导出配置属性
     * @return {@link ExcelExporter} 实例
     */
    @Bean
    @ConditionalOnMissingBean(ExcelExporter.class)
    public ExcelExporter excelExporter(CudxExportProperties properties) {
        return new PoiExcelExporter(properties);
    }
}
