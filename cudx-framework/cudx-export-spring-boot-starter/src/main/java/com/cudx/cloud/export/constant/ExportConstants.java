package com.cudx.cloud.export.constant;

/**
 * Excel (XLSX) 导出通用常量定义。
 */
public final class ExportConstants {

    /** 私有构造器，禁止外部实例化 */
    private ExportConstants() {
    }

    /**
     * 标准 XLSX MIME 类型。
     */
    public static final String XLSX_CONTENT_TYPE =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    /**
     * XLSX 文件扩展名。
     */
    public static final String XLSX_EXTENSION = ".xlsx";

    /**
     * 默认工作表名称。
     */
    public static final String DEFAULT_SHEET_NAME = "Sheet1";

    /**
     * 默认流式写入内存窗口行数（SXSSFWorkbook）。
     */
    public static final int DEFAULT_ROW_ACCESS_WINDOW_SIZE = 500;

    /**
     * 单 Sheet 最大导出行数默认上限。
     */
    public static final int DEFAULT_MAX_ROWS_PER_SHEET = 200_000;

    /**
     * 默认日期时间格式化模板。
     */
    public static final String DEFAULT_DATE_TIME_PATTERN = "yyyy-MM-dd HH:mm:ss";

    /**
     * 默认时区标识。
     */
    public static final String DEFAULT_ZONE_ID = "Asia/Shanghai";

    /**
     * 自动估算列宽最小字符数。
     */
    public static final int MIN_COLUMN_WIDTH_CHARS = 10;

    /**
     * 自动估算列宽最大字符数。
     */
    public static final int MAX_COLUMN_WIDTH_CHARS = 50;

    /**
     * Excel 列宽单位换算系数（POI 单位为 1/256 字符宽）。
     */
    public static final int POI_CHAR_WIDTH_UNIT = 256;

    /**
     * 单元格内边距字符补偿。
     */
    public static final int COLUMN_WIDTH_PADDING_CHARS = 4;

    /**
     * 布尔值默认真值文案。
     */
    public static final String DEFAULT_TRUE_TEXT = "是";

    /**
     * 布尔值默认假值文案。
     */
    public static final String DEFAULT_FALSE_TEXT = "否";

    /**
     * 工作表名称最大允许长度（Excel 规范限制为 31 字符）。
     */
    public static final int MAX_SHEET_NAME_LENGTH = 31;

    /**
     * 单元格文本最大允许长度（Excel 规范限制为 32767 字符）。
     */
    public static final int MAX_CELL_TEXT_LENGTH = 32_767;
}
