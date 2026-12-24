package com.cudx.cloud.export.model;

import com.cudx.cloud.export.constant.ExportConstants;

import java.util.List;
import java.util.Objects;

/**
 * 单个 Excel 工作表（Sheet）的导出规格描述。
 *
 * @param sheetName    工作表名称（为空时默认 {@value ExportConstants#DEFAULT_SHEET_NAME}）
 * @param noticeBanner 可选顶部提示/合规水印横幅行（非空时置于第 1 行并自动跨列合并）
 * @param columns      列定义列表
 * @param rows         待导出数据行列表
 * @param <T>          行数据类型
 */
public record ExportSheetSpec<T>(
        String sheetName,
        String noticeBanner,
        List<ExportColumnDef<T>> columns,
        List<T> rows
) {

    /**
     * 紧凑构造校验，补齐默认 Sheet 名并防御空列表。
     */
    public ExportSheetSpec {
        sheetName = (sheetName != null && !sheetName.isBlank()) ? sheetName.trim() : ExportConstants.DEFAULT_SHEET_NAME;
        Objects.requireNonNull(columns, "columns must not be null");
        if (columns.isEmpty()) {
            throw new IllegalArgumentException("columns must not be empty");
        }
        rows = rows != null ? rows : List.of();
    }

    /**
     * 构造不含顶部横幅的工作表导出规格。
     *
     * @param sheetName 工作表名称
     * @param columns   列定义列表
     * @param rows      待导出数据行
     * @param <T>       行数据类型
     * @return 工作表导出规格
     */
    public static <T> ExportSheetSpec<T> of(String sheetName, List<ExportColumnDef<T>> columns, List<T> rows) {
        return new ExportSheetSpec<>(sheetName, null, columns, rows);
    }

    /**
     * 构造带顶部合规水印/说明横幅的工作表导出规格。
     *
     * @param sheetName    工作表名称
     * @param noticeBanner 顶部横幅说明文案
     * @param columns      列定义列表
     * @param rows         待导出数据行
     * @param <T>          行数据类型
     * @return 工作表导出规格
     */
    public static <T> ExportSheetSpec<T> withBanner(
            String sheetName,
            String noticeBanner,
            List<ExportColumnDef<T>> columns,
            List<T> rows
    ) {
        return new ExportSheetSpec<>(sheetName, noticeBanner, columns, rows);
    }
}
