package com.cudx.cloud.export.core;

import com.cudx.cloud.export.config.CudxExportProperties;
import com.cudx.cloud.export.constant.ExportConstants;
import com.cudx.cloud.export.model.ExportColumnDef;
import com.cudx.cloud.export.model.ExportFile;
import com.cudx.cloud.export.model.ExportSheetSpec;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.WorkbookUtil;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 基于 Apache POI {@link SXSSFWorkbook} 的流式 Excel (XLSX) 导出实现。
 * <p>特性：低内存滑动窗口写入、Java 21 {@code record} 与 POJO 双支持、顶部合规水印横幅、冻结表头、
 * 自动估算中英文列宽、统一日期时间格式化以及 Excel 公式注入防护。</p>
 */
@Slf4j
public class PoiExcelExporter implements ExcelExporter {

    private static final DateTimeFormatter FILE_TS_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final DateTimeFormatter LOCAL_DATE_FORMATTER = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final float BANNER_ROW_HEIGHT_PT = 22f;
    private static final float HEADER_ROW_HEIGHT_PT = 24f;
    private static final float DATA_ROW_HEIGHT_PT = 20f;
    private static final short FONT_SIZE_BANNER = 9;
    private static final short FONT_SIZE_HEADER = 10;
    private static final short FONT_SIZE_DATA = 10;

    private final CudxExportProperties properties;
    private final ZoneId defaultZoneId;
    private final ConcurrentMap<String, DateTimeFormatter> formatterCache = new ConcurrentHashMap<>();

    /**
     * 构造 POI 流式 Excel 导出器。
     *
     * @param properties 导出配置属性
     */
    public PoiExcelExporter(CudxExportProperties properties) {
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.defaultZoneId = ZoneId.of(
                properties.getDefaultZoneId() != null && !properties.getDefaultZoneId().isBlank()
                        ? properties.getDefaultZoneId()
                        : ExportConstants.DEFAULT_ZONE_ID
        );
    }

    @Override
    public <T> byte[] export(Class<T> modelClass, List<T> rows) {
        return export(modelClass, rows, ExportConstants.DEFAULT_SHEET_NAME, null);
    }

    @Override
    public <T> byte[] export(Class<T> modelClass, List<T> rows, String sheetName, String noticeBanner) {
        List<ExportColumnDef<T>> columns = ExportColumnResolver.resolve(modelClass);
        ExportSheetSpec<T> spec = new ExportSheetSpec<>(sheetName, noticeBanner, columns, rows);
        return exportSheet(spec);
    }

    @Override
    public <T> byte[] exportSheet(ExportSheetSpec<T> sheetSpec) {
        Objects.requireNonNull(sheetSpec, "sheetSpec must not be null");
        return exportSheets(List.of(sheetSpec));
    }

    @Override
    public byte[] exportSheets(List<ExportSheetSpec<?>> sheets) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            writeSheets(sheets, baos);
            return baos.toByteArray();
        } catch (IOException ex) {
            log.warn("缓冲生成 XLSX 导出字节流失败：{}", ex.getMessage(), ex);
            throw new IllegalStateException("生成 Excel 文件失败", ex);
        }
    }

    @Override
    public void writeSheets(List<ExportSheetSpec<?>> sheets, OutputStream outputStream) {
        Objects.requireNonNull(sheets, "sheets must not be null");
        Objects.requireNonNull(outputStream, "outputStream must not be null");
        if (sheets.isEmpty()) {
            throw new IllegalArgumentException("sheets must not be empty");
        }

        int windowSize = Math.max(1, properties.getRowAccessWindowSize());
        try (SXSSFWorkbook workbook = new SXSSFWorkbook(windowSize)) {
            workbook.setCompressTempFiles(true);
            StyleBundle styles = createStyles(workbook);
            java.util.Set<String> usedSheetNames = new java.util.HashSet<>();

            for (int index = 0; index < sheets.size(); index++) {
                writeSingleSheet(workbook, sheets.get(index), styles, index + 1, usedSheetNames);
            }
            workbook.write(outputStream);
            outputStream.flush();
        } catch (IOException ex) {
            log.warn("写入 XLSX 工作簿到输出流失败：{}", ex.getMessage(), ex);
            throw new IllegalStateException("写入 Excel 输出流失败", ex);
        }
    }

    @Override
    public <T> ExportFile exportFile(String filenamePrefix, ExportSheetSpec<T> sheetSpec) {
        String safePrefix = (filenamePrefix != null && !filenamePrefix.isBlank()) ? filenamePrefix.trim() : "export";
        String timestamp = FILE_TS_FORMATTER.format(OffsetDateTime.now(defaultZoneId));
        byte[] content = exportSheet(sheetSpec);
        return ExportFile.xlsx(safePrefix + "-" + timestamp + ExportConstants.XLSX_EXTENSION, content);
    }

    /**
     * 将单个工作表定义写入流式工作簿（含行数上限校验、提示横幅、表头、数据行、冻结首行与列宽适配）。
     *
     * @param workbook       SXSSF 流式工作簿
     * @param spec           工作表导出规约
     * @param styles         预构建样式集合
     * @param sheetIndex     工作表序号（从 1 开始）
     * @param usedSheetNames 已占用的工作表名集合（用于去重）
     * @param <T>            行数据类型
     */
    @SuppressWarnings("unchecked")
    private <T> void writeSingleSheet(
            SXSSFWorkbook workbook,
            ExportSheetSpec<T> spec,
            StyleBundle styles,
            int sheetIndex,
            java.util.Set<String> usedSheetNames
    ) {
        int maxRows = properties.getMaxRowsPerSheet();
        if (maxRows > 0 && spec.rows().size() > maxRows) {
            throw new IllegalArgumentException(
                    "单工作表导出行数(" + spec.rows().size() + ")超出上限(" + maxRows + ")"
            );
        }

        String safeName = resolveUniqueSheetName(spec.sheetName(), sheetIndex, usedSheetNames);
        Sheet sheet = workbook.createSheet(safeName);
        List<ExportColumnDef<T>> columns = spec.columns();
        int colCount = columns.size();
        int[] maxWidths = new int[colCount];

        int rowIdx = 0;
        if (spec.noticeBanner() != null && !spec.noticeBanner().isBlank()) {
            Row bannerRow = sheet.createRow(rowIdx++);
            bannerRow.setHeightInPoints(BANNER_ROW_HEIGHT_PT);
            Cell bannerCell = bannerRow.createCell(0);
            bannerCell.setCellValue(truncateText(sanitizeFormula(spec.noticeBanner())));
            bannerCell.setCellStyle(styles.bannerStyle());
            if (colCount > 1) {
                sheet.addMergedRegion(new CellRangeAddress(0, 0, 0, colCount - 1));
            }
        }

        int headerRowIdx = rowIdx++;
        Row headerRow = sheet.createRow(headerRowIdx);
        headerRow.setHeightInPoints(HEADER_ROW_HEIGHT_PT);
        for (int c = 0; c < colCount; c++) {
            String title = columns.get(c).title();
            Cell cell = headerRow.createCell(c);
            cell.setCellValue(truncateText(title));
            cell.setCellStyle(styles.headerStyle());
            maxWidths[c] = estimateDisplayWidth(title);
        }

        for (T rowData : spec.rows()) {
            Row dataRow = sheet.createRow(rowIdx++);
            dataRow.setHeightInPoints(DATA_ROW_HEIGHT_PT);
            for (int c = 0; c < colCount; c++) {
                ExportColumnDef<T> colDef = columns.get(c);
                Object rawValue = colDef.valueExtractor().apply(rowData);
                int widthChars = writeCellValue(dataRow.createCell(c), rawValue, colDef, styles);
                if (widthChars > maxWidths[c]) {
                    maxWidths[c] = widthChars;
                }
            }
        }

        if (properties.isFreezeHeader()) {
            sheet.createFreezePane(0, headerRowIdx + 1);
        }
        applyColumnWidths(sheet, columns, maxWidths);
    }

    /**
     * 按值类型将单个单元格数据写入 Excel 并返回估算显示字符宽度。
     *
     * @param cell     目标单元格
     * @param rawValue 原始列值
     * @param colDef   列定义
     * @param styles   预构建样式集合
     * @return 估算的显示字符宽度
     */
    private int writeCellValue(
            Cell cell,
            Object rawValue,
            ExportColumnDef<?> colDef,
            StyleBundle styles
    ) {
        if (rawValue == null) {
            cell.setCellStyle(styles.textStyle());
            String fallback = colDef.defaultValue();
            if (!fallback.isEmpty()) {
                cell.setCellValue(truncateText(sanitizeFormula(fallback)));
                return estimateDisplayWidth(fallback);
            }
            return 0;
        }

        if (rawValue instanceof Number num) {
            cell.setCellStyle(styles.numberStyle());
            double numericValue = (num instanceof BigDecimal bd) ? bd.doubleValue() : num.doubleValue();
            cell.setCellValue(numericValue);
            return estimateDisplayWidth(num.toString());
        }

        if (rawValue instanceof Boolean bool) {
            String text = Boolean.TRUE.equals(bool) ? colDef.trueText() : colDef.falseText();
            cell.setCellStyle(styles.centerTextStyle());
            cell.setCellValue(text);
            return estimateDisplayWidth(text);
        }

        String formatted = formatNonPrimitiveValue(rawValue, colDef.datePattern());
        String safeText = truncateText(sanitizeFormula(formatted));
        cell.setCellStyle(styles.textStyle());
        cell.setCellValue(safeText);
        return estimateDisplayWidth(safeText);
    }

    /**
     * 将日期时间或其他非基础类型值格式化为展示文本。
     *
     * @param value       非基础类型值
     * @param datePattern 自定义日期时间格式（可为空）
     * @return 格式化后的字符串
     */
    private String formatNonPrimitiveValue(Object value, String datePattern) {
        if (value instanceof OffsetDateTime odt) {
            return resolveFormatter(datePattern).format(odt.atZoneSameInstant(defaultZoneId));
        }
        if (value instanceof ZonedDateTime zdt) {
            return resolveFormatter(datePattern).format(zdt.withZoneSameInstant(defaultZoneId));
        }
        if (value instanceof Instant instant) {
            return resolveFormatter(datePattern).format(instant.atZone(defaultZoneId));
        }
        if (value instanceof LocalDateTime ldt) {
            return resolveFormatter(datePattern).format(ldt);
        }
        if (value instanceof LocalDate ld) {
            return (datePattern != null && !datePattern.isBlank())
                    ? resolveFormatter(datePattern).format(ld)
                    : LOCAL_DATE_FORMATTER.format(ld);
        }
        if (value instanceof Date date) {
            return resolveFormatter(datePattern).format(date.toInstant().atZone(defaultZoneId));
        }
        return String.valueOf(value);
    }

    /**
     * 按自定义或默认日期格式从缓存解析 {@link DateTimeFormatter}。
     *
     * @param customPattern 列级自定义格式（可为空）
     * @return 对应的日期时间格式化器
     */
    private DateTimeFormatter resolveFormatter(String customPattern) {
        String pattern = (customPattern != null && !customPattern.isBlank())
                ? customPattern
                : properties.getDefaultDateTimePattern();
        String safePattern = (pattern != null && !pattern.isBlank())
                ? pattern
                : ExportConstants.DEFAULT_DATE_TIME_PATTERN;
        return formatterCache.computeIfAbsent(safePattern, DateTimeFormatter::ofPattern);
    }

    /**
     * 根据列定义固定宽度或采样最大宽度设置工作表各列宽度。
     *
     * @param sheet     目标工作表
     * @param columns   列定义列表
     * @param maxWidths 各列采样到的最大显示宽度
     */
    private void applyColumnWidths(Sheet sheet, List<? extends ExportColumnDef<?>> columns, int[] maxWidths) {
        for (int c = 0; c < columns.size(); c++) {
            int fixedWidth = columns.get(c).width();
            int targetChars;
            if (fixedWidth > 0) {
                targetChars = fixedWidth;
            } else if (properties.isAutoSizeColumns()) {
                int estimated = maxWidths[c] + ExportConstants.COLUMN_WIDTH_PADDING_CHARS;
                targetChars = Math.max(
                        ExportConstants.MIN_COLUMN_WIDTH_CHARS,
                        Math.min(estimated, ExportConstants.MAX_COLUMN_WIDTH_CHARS)
                );
            } else {
                targetChars = ExportConstants.MIN_COLUMN_WIDTH_CHARS + ExportConstants.COLUMN_WIDTH_PADDING_CHARS;
            }
            sheet.setColumnWidth(c, targetChars * ExportConstants.POI_CHAR_WIDTH_UNIT);
        }
    }

    /**
     * 对可能触发 Excel 公式注入的前导特殊字符添加单引号转义。
     *
     * @param text 原始单元格文本
     * @return 防公式注入处理后的安全文本
     */
    private String sanitizeFormula(String text) {
        if (!properties.isSanitizeFormulas() || text == null || text.isEmpty()) {
            return text;
        }
        char first = text.charAt(0);
        if (first == '=' || first == '@' || first == '\t' || first == '\r') {
            return "'" + text;
        }
        if ((first == '+' || first == '-') && text.length() > 1) {
            return "'" + text;
        }
        return text;
    }

    /**
     * 截断超长单元格文本，防止超出 Excel 单单元格字符上限。
     *
     * @param text 原始文本
     * @return 长度受控的文本
     */
    private String truncateText(String text) {
        if (text == null || text.length() <= ExportConstants.MAX_CELL_TEXT_LENGTH) {
            return text;
        }
        return text.substring(0, ExportConstants.MAX_CELL_TEXT_LENGTH - 3) + "...";
    }

    /**
     * 生成在当前工作簿内唯一且符合 Excel 命名规范的工作表名称。
     *
     * @param rawName        原始工作表名
     * @param sheetIndex     工作表序号
     * @param usedSheetNames 已使用的工作表名集合
     * @return 唯一且合法的工作表名称
     */
    private String resolveUniqueSheetName(String rawName, int sheetIndex, java.util.Set<String> usedSheetNames) {
        String base = sanitizeSheetName(rawName, sheetIndex);
        String candidate = base;
        int suffix = 2;
        while (!usedSheetNames.add(candidate.toLowerCase(java.util.Locale.ROOT))) {
            String tag = "_" + suffix++;
            int maxBaseLen = Math.max(1, ExportConstants.MAX_SHEET_NAME_LENGTH - tag.length());
            String prefix = base.length() > maxBaseLen ? base.substring(0, maxBaseLen) : base;
            candidate = prefix + tag;
        }
        return candidate;
    }

    /**
     * 清理工作表名称中的非法字符并按最大长度截断。
     *
     * @param rawName    原始工作表名
     * @param sheetIndex 兜底工作表序号
     * @return 合法的工作表名称
     */
    private String sanitizeSheetName(String rawName, int sheetIndex) {
        String candidate = (rawName != null && !rawName.isBlank()) ? rawName.trim() : "Sheet" + sheetIndex;
        String safe = WorkbookUtil.createSafeSheetName(candidate);
        if (safe.length() > ExportConstants.MAX_SHEET_NAME_LENGTH) {
            return safe.substring(0, ExportConstants.MAX_SHEET_NAME_LENGTH);
        }
        return safe;
    }

    /**
     * 估算文本在 Excel 中的显示宽度（非 ASCII 字符按双倍宽计算，最多采样前 120 字符）。
     *
     * @param text 待估算文本
     * @return 估算显示宽度
     */
    private int estimateDisplayWidth(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int width = 0;
        int sampleLimit = Math.min(text.length(), 120);
        for (int i = 0; i < sampleLimit; i++) {
            char ch = text.charAt(i);
            width += (ch > 0x7F) ? 2 : 1;
        }
        return width;
    }

    /**
     * 为工作簿预创建横幅、表头、文本、居中文本与数值五套统一单元格样式。
     *
     * @param workbook SXSSF 工作簿
     * @return 预构建样式集合
     */
    private StyleBundle createStyles(SXSSFWorkbook workbook) {
        Font bannerFont = workbook.createFont();
        bannerFont.setFontHeightInPoints(FONT_SIZE_BANNER);
        bannerFont.setItalic(true);
        bannerFont.setColor(IndexedColors.GREY_50_PERCENT.getIndex());

        CellStyle bannerStyle = workbook.createCellStyle();
        bannerStyle.setFont(bannerFont);
        bannerStyle.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
        bannerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        bannerStyle.setAlignment(HorizontalAlignment.LEFT);
        bannerStyle.setVerticalAlignment(VerticalAlignment.CENTER);

        Font headerFont = workbook.createFont();
        headerFont.setFontHeightInPoints(FONT_SIZE_HEADER);
        headerFont.setBold(true);
        headerFont.setColor(IndexedColors.WHITE.getIndex());

        CellStyle headerStyle = workbook.createCellStyle();
        headerStyle.setFont(headerFont);
        headerStyle.setFillForegroundColor(IndexedColors.DARK_TEAL.getIndex());
        headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        headerStyle.setAlignment(HorizontalAlignment.CENTER);
        headerStyle.setVerticalAlignment(VerticalAlignment.CENTER);
        applyThinBorder(headerStyle);

        Font dataFont = workbook.createFont();
        dataFont.setFontHeightInPoints(FONT_SIZE_DATA);

        CellStyle textStyle = workbook.createCellStyle();
        textStyle.setFont(dataFont);
        textStyle.setAlignment(HorizontalAlignment.LEFT);
        textStyle.setVerticalAlignment(VerticalAlignment.CENTER);
        applyThinBorder(textStyle);

        CellStyle centerTextStyle = workbook.createCellStyle();
        centerTextStyle.setFont(dataFont);
        centerTextStyle.setAlignment(HorizontalAlignment.CENTER);
        centerTextStyle.setVerticalAlignment(VerticalAlignment.CENTER);
        applyThinBorder(centerTextStyle);

        CellStyle numberStyle = workbook.createCellStyle();
        numberStyle.setFont(dataFont);
        numberStyle.setAlignment(HorizontalAlignment.RIGHT);
        numberStyle.setVerticalAlignment(VerticalAlignment.CENTER);
        applyThinBorder(numberStyle);

        return new StyleBundle(bannerStyle, headerStyle, textStyle, centerTextStyle, numberStyle);
    }

    /**
     * 为单元格样式统一应用浅灰细边框。
     *
     * @param style 目标单元格样式
     */
    private void applyThinBorder(CellStyle style) {
        short borderColor = IndexedColors.GREY_25_PERCENT.getIndex();
        style.setBorderTop(BorderStyle.THIN);
        style.setBorderBottom(BorderStyle.THIN);
        style.setBorderLeft(BorderStyle.THIN);
        style.setBorderRight(BorderStyle.THIN);
        style.setTopBorderColor(borderColor);
        style.setBottomBorderColor(borderColor);
        style.setLeftBorderColor(borderColor);
        style.setRightBorderColor(borderColor);
    }

    private record StyleBundle(
            CellStyle bannerStyle,
            CellStyle headerStyle,
            CellStyle textStyle,
            CellStyle centerTextStyle,
            CellStyle numberStyle
    ) {
    }
}
