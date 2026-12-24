package com.cudx.cloud.export.config;

import com.cudx.cloud.export.constant.ExportConstants;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Excel (XLSX) 数据导出 Starter 全局配置属性。
 */
@Data
@ConfigurationProperties(prefix = "cudx.export")
public class CudxExportProperties {

    /**
     * 是否启用数据导出自动装配。
     */
    private boolean enabled = true;

    /**
     * SXSSF 流式写入在内存中保留的滑动窗口行数，超出部分自动落盘临时文件以降低堆内存占用。
     */
    private int rowAccessWindowSize = ExportConstants.DEFAULT_ROW_ACCESS_WINDOW_SIZE;

    /**
     * 单个工作表允许导出的最大行数上限，防止超大查询引发 OOM。
     */
    private int maxRowsPerSheet = ExportConstants.DEFAULT_MAX_ROWS_PER_SHEET;

    /**
     * 默认日期时间格式化模板。
     */
    private String defaultDateTimePattern = ExportConstants.DEFAULT_DATE_TIME_PATTERN;

    /**
     * 默认时区标识（用于格式化 {@link java.time.Instant} 与 {@link java.time.OffsetDateTime}）。
     */
    private String defaultZoneId = ExportConstants.DEFAULT_ZONE_ID;

    /**
     * 是否启用 Excel 公式注入（Formula Injection）防护，自动转义以 {@code = + - @} 开头的字符串。
     */
    private boolean sanitizeFormulas = true;

    /**
     * 是否在未显式指定列宽时按表头与采样数据自动估算列宽。
     */
    private boolean autoSizeColumns = true;

    /**
     * 是否冻结表头行（方便用户在 Excel 中向下滚动查阅数据）。
     */
    private boolean freezeHeader = true;
}
