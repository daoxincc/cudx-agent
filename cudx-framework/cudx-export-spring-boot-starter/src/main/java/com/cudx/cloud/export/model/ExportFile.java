package com.cudx.cloud.export.model;

import com.cudx.cloud.export.constant.ExportConstants;

import java.util.Arrays;
import java.util.Objects;

/**
 * 导出的文件二进制载荷载体。
 *
 * @param filename    建议下载文件名（含扩展名）
 * @param contentType HTTP Content-Type
 * @param content     文件字节数组
 */
public record ExportFile(
        String filename,
        String contentType,
        byte[] content
) {

    /**
     * 紧凑构造校验，确保文件名与字节内容非空。
     */
    public ExportFile {
        Objects.requireNonNull(filename, "filename must not be null");
        contentType = (contentType != null && !contentType.isBlank()) ? contentType : ExportConstants.XLSX_CONTENT_TYPE;
        content = content != null ? content : new byte[0];
    }

    /**
     * 构造标准 XLSX 导出文件载体。
     *
     * @param filename 文件名（若未以 {@code .xlsx} 结尾将自动补齐）
     * @param content  XLSX 文件字节数组
     * @return XLSX 导出文件载体
     */
    public static ExportFile xlsx(String filename, byte[] content) {
        String normalized = filename.endsWith(ExportConstants.XLSX_EXTENSION)
                ? filename
                : filename + ExportConstants.XLSX_EXTENSION;
        return new ExportFile(normalized, ExportConstants.XLSX_CONTENT_TYPE, content);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof ExportFile that)) {
            return false;
        }
        return Objects.equals(filename, that.filename)
                && Objects.equals(contentType, that.contentType)
                && Arrays.equals(content, that.content);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(filename, contentType);
        result = 31 * result + Arrays.hashCode(content);
        return result;
    }

    @Override
    public String toString() {
        return "ExportFile[filename=" + filename + ", contentType=" + contentType + ", size=" + content.length + "]";
    }
}
