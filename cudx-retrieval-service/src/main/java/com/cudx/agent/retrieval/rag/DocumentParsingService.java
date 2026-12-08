package com.cudx.agent.retrieval.rag;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 本地文档解析与文本切片服务。
 * <p>
 * 支持 PDF（Apache PDFBox 3.x）、HTML（Jsoup）以及 Markdown / TXT / JSON / YAML / 源代码等纯文本文件，
 * 并按可配置的窗口大小与重叠度切分为适合 Hybrid RAG 索引的语义段落。
 */
@Service
public class DocumentParsingService {

    /**
     * 从上传文件字节流中提取纯文本内容。
     *
     * @param fileName 文件名（用于识别扩展名）
     * @param bytes    文件原始字节
     * @return 提取后的规范化文本
     * @throws IOException PDF 或文本解析异常
     */
    public String extractText(String fileName, byte[] bytes) throws IOException {
        String lower = fileName != null ? fileName.toLowerCase() : "";
        if (lower.endsWith(".pdf")) {
            try (PDDocument doc = Loader.loadPDF(bytes)) {
                PDFTextStripper stripper = new PDFTextStripper();
                return normalizeWhitespace(stripper.getText(doc));
            }
        }
        String raw = new String(bytes, StandardCharsets.UTF_8);
        if (lower.endsWith(".html") || lower.endsWith(".htm")) {
            return normalizeWhitespace(Jsoup.parse(raw).text());
        }
        return normalizeWhitespace(raw);
    }

    /**
     * 将长文本按指定块大小与重叠长度进行滑窗切片，尽量在换行或句末断句。
     *
     * @param text         待切片原文
     * @param chunkSize    单片目标字符数（默认 800）
     * @param chunkOverlap 相邻切片重叠字符数（默认 120）
     * @return 非空切片列表
     */
    public List<String> chunkText(String text, int chunkSize, int chunkOverlap) {
        List<String> chunks = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return chunks;
        }
        int safeSize = Math.max(200, chunkSize);
        int safeOverlap = Math.max(0, Math.min(chunkOverlap, safeSize / 2));

        int start = 0;
        int len = text.length();
        while (start < len) {
            int end = Math.min(len, start + safeSize);
            if (end < len) {
                // 优先在窗口后半段的换行或中英文句号处优雅切分
                int breakPos = findBestBreak(text, start + safeSize / 2, end);
                if (breakPos > start) {
                    end = breakPos;
                }
            }
            String piece = text.substring(start, end).trim();
            if (!piece.isEmpty()) {
                chunks.add(piece);
            }
            if (end >= len) {
                break;
            }
            start = Math.max(end - safeOverlap, start + 1);
        }
        return chunks;
    }

    private int findBestBreak(String text, int minPos, int maxPos) {
        for (int i = maxPos - 1; i >= minPos; i--) {
            char c = text.charAt(i);
            if (c == '\n' || c == '。' || c == '！' || c == '？' || c == '.' || c == ';' || c == '；') {
                return i + 1;
            }
        }
        return maxPos;
    }

    private String normalizeWhitespace(String input) {
        if (input == null) {
            return "";
        }
        return input.replace("\r\n", "\n")
                .replace("\r", "\n")
                .replaceAll("\n{3,}", "\n\n")
                .trim();
    }
}
