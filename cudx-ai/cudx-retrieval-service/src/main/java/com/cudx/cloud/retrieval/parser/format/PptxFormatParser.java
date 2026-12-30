package com.cudx.cloud.retrieval.parser.format;

import com.cudx.cloud.retrieval.enums.BlockType;
import com.cudx.cloud.retrieval.model.DocumentBlock;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTableCell;
import org.apache.poi.xslf.usermodel.XSLFTableRow;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * PowerPoint（.pptx）演示文稿格式解析器。
 * <p>
 * 逐页提取幻灯片文本框与表格内容，保留页码与幻灯片章节路径。
 */
@Component
public class PptxFormatParser implements FormatDocumentParser {

    @Override
    public Set<String> supportedFileTypes() {
        return Set.of("pptx");
    }

    @Override
    public ParsedDocument parse(FormatParseContext ctx) throws IOException {
        List<DocumentBlock> blocks = new ArrayList<>();
        int order = 0;
        int totalSlides;

        try (XMLSlideShow ppt = new XMLSlideShow(new ByteArrayInputStream(ctx.bytes()))) {
            List<XSLFSlide> slides = ppt.getSlides();
            totalSlides = slides.size();
            for (int i = 0; i < slides.size(); i++) {
                int slideNo = i + 1;
                XSLFSlide slide = slides.get(i);
                String slideLabel = "Slide " + slideNo;
                List<String> path = List.of(slideLabel);
                blocks.add(new DocumentBlock(
                        order++, BlockType.HEADING, 2, path, slideNo, "## " + slideLabel, List.of(), Map.of("slideNo", slideNo)
                ));
                for (XSLFShape shape : slide.getShapes()) {
                    if (shape instanceof XSLFTextShape textShape) {
                        String text = textShape.getText() != null
                                ? StructuredParserSupport.normalizeLineBreaks(textShape.getText()).trim() : "";
                        if (!text.isEmpty()) {
                            blocks.add(new DocumentBlock(
                                    order++, BlockType.PARAGRAPH, 0, path, slideNo, text, List.of(), Map.of("slideNo", slideNo)
                            ));
                        }
                    } else if (shape instanceof XSLFTable table) {
                        StructuredParserSupport.TableExtraction ext = extractSlideTable(table);
                        if (!ext.markdown().isBlank()) {
                            blocks.add(new DocumentBlock(
                                    order++, BlockType.TABLE, 0, path, slideNo, ext.markdown(), ext.headers(), Map.of("slideNo", slideNo)
                            ));
                        }
                    }
                }
            }
        }
        return new ParsedDocument(ctx.fileName(), ctx.fileType(), ctx.parserCode(), totalSlides,
                Map.of("slideCount", totalSlides), blocks);
    }

    /**
     * 将幻灯片中的表格转换为标准 Markdown 表格。
     *
     * @param table PowerPoint 幻灯片表格对象
     * @return 结构化表格提取结果
     */
    private StructuredParserSupport.TableExtraction extractSlideTable(XSLFTable table) {
        List<List<String>> rows = new ArrayList<>();
        for (XSLFTableRow row : table.getRows()) {
            List<String> cells = new ArrayList<>();
            for (XSLFTableCell cell : row.getCells()) {
                cells.add(StructuredParserSupport.sanitizeTableCell(cell.getText()));
            }
            if (cells.stream().anyMatch(c -> !c.isEmpty())) {
                rows.add(cells);
            }
        }
        return StructuredParserSupport.buildMarkdownTable(rows);
    }
}
