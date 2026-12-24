package com.cudx.cloud.export.core;

import com.cudx.cloud.export.model.ExportFile;
import com.cudx.cloud.export.model.ExportSheetSpec;

import java.io.OutputStream;
import java.util.List;

/**
 * Excel (XLSX) 流式数据导出核心接口。
 */
public interface ExcelExporter {

    /**
     * 使用模型类上的 {@link com.cudx.cloud.export.annotation.ExportColumn} 注解导出单 Sheet XLSX 字节流。
     *
     * @param modelClass 导出模型类（支持 Java {@code record} 与普通 POJO）
     * @param rows       待导出数据行
     * @param <T>        行数据类型
     * @return XLSX 文件字节数组
     */
    <T> byte[] export(Class<T> modelClass, List<T> rows);

    /**
     * 使用模型类注解导出带自定义工作表名称与顶部合规水印横幅的 XLSX 字节流。
     *
     * @param modelClass   导出模型类
     * @param rows         待导出数据行
     * @param sheetName    工作表名称
     * @param noticeBanner 可选顶部横幅文案（为空时不渲染横幅行）
     * @param <T>          行数据类型
     * @return XLSX 文件字节数组
     */
    <T> byte[] export(Class<T> modelClass, List<T> rows, String sheetName, String noticeBanner);

    /**
     * 按编程式工作表规格导出单 Sheet XLSX 字节流。
     *
     * @param sheetSpec 工作表导出规格
     * @param <T>       行数据类型
     * @return XLSX 文件字节数组
     */
    <T> byte[] exportSheet(ExportSheetSpec<T> sheetSpec);

    /**
     * 按编程式工作表规格导出多 Sheet XLSX 字节流。
     *
     * @param sheets 工作表规格列表
     * @return XLSX 文件字节数组
     */
    byte[] exportSheets(List<ExportSheetSpec<?>> sheets);

    /**
     * 将多 Sheet XLSX 数据直接流式写入目标输出流（适合大文件导出以减少内存峰值）。
     *
     * @param sheets       工作表规格列表
     * @param outputStream 目标输出流（调用方负责关闭）
     */
    void writeSheets(List<ExportSheetSpec<?>> sheets, OutputStream outputStream);

    /**
     * 一键生成带时间戳文件名（{@code <prefix>-yyyyMMdd-HHmmss.xlsx}）的导出文件载体。
     *
     * @param filenamePrefix 文件名前缀
     * @param sheetSpec      工作表导出规格
     * @param <T>            行数据类型
     * @return XLSX 导出文件载体
     */
    <T> ExportFile exportFile(String filenamePrefix, ExportSheetSpec<T> sheetSpec);
}
