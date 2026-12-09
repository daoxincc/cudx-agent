package com.cudx.agent.retrieval.rag;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 本地文档解析与多策略智能切片服务。
 * <p>
 * 支持 5 种可选切片方案：
 * <ul>
 *     <li>{@code RECURSIVE}（默认推荐）：按「双换行段落 → 单换行 → 中英文句末 → 分号逗号 → 字符」递归切分，保持语义完整；</li>
 *     <li>{@code PARENT_CHILD}（父子分块）：先切大粒度的父块保留完整上下文，再将每个父块切分为小粒度子块用于高精度向量与关键词检索，命中后自动回溯完整父块；</li>
 *     <li>{@code MARKDOWN}：按 Markdown 标题层级（{@code # / ## / ###}）结构化切分，自动为子切片补全标题路径并保护代码块不被截断；</li>
 *     <li>{@code PARAGRAPH}：按空行或自定义分隔符（如 {@code ---}）切分，并自动合并过短段落；</li>
 *     <li>{@code FIXED}：经典固定字符滑窗切分。</li>
 * </ul>
 */
@Service
public class DocumentParsingService {

    /**
     * 父子切片单元：用于 {@code PARENT_CHILD} 策略，记录子块正文及其所属父块编号与父块全文。
     *
     * @param parentIndex   所属父块序号（从 0 开始）
     * @param parentContent 所属父块完整上下文
     * @param childContent  用于建索引与匹配的小粒度子块正文
     */
    public record ParentChildChunk(int parentIndex, String parentContent, String childContent) {}

    private static final Pattern MD_HEADING_PATTERN = Pattern.compile("^(#{1,6})\\s+(.+)$");
    private static final List<String> RECURSIVE_SEPARATORS = List.of("\n\n", "\n", "。", "！", "？", ". ", "! ", "? ", "；", ";", "，", ", ");

    /**
     * 从上传文件字节流中提取纯文本内容。
     */
    public String extractText(String fileName, byte[] bytes) throws IOException {
        String lower = fileName != null ? fileName.toLowerCase() : "";
        if (lower.endsWith(".pdf")) {
            try (PDDocument doc = Loader.loadPDF(bytes)) {
                PDFTextStripper stripper = new PDFTextStripper();
                stripper.setSortByPosition(true);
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
     * 按指定策略执行文档切片。
     *
     * @param text           文档全文
     * @param strategy       切片策略（RECURSIVE / MARKDOWN / PARAGRAPH / FIXED）
     * @param chunkSize      单片目标字符数
     * @param chunkOverlap   相邻切片重叠字符数
     * @param customDelimiter 自定义分隔符（PARAGRAPH 策略下生效，可为空）
     * @return 非空切片文本列表
     */
    public List<String> chunkText(String text, String strategy, int chunkSize, int chunkOverlap, String customDelimiter) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        int safeSize = Math.max(150, chunkSize);
        int safeOverlap = Math.max(0, Math.min(chunkOverlap, safeSize / 2));
        String mode = (strategy == null || strategy.isBlank()) ? "RECURSIVE" : strategy.trim().toUpperCase(Locale.ROOT);

        return switch (mode) {
            case "MARKDOWN" -> chunkByMarkdownHeadings(text, safeSize, safeOverlap);
            case "PARAGRAPH" -> chunkByParagraphOrDelimiter(text, safeSize, safeOverlap, customDelimiter);
            case "FIXED" -> chunkByFixedWindow(text, safeSize, safeOverlap);
            default -> chunkRecursively(text, safeSize, safeOverlap);
        };
    }

    /**
     * 执行父子分块（Parent-Child Chunking）：
     * 先按大窗口（{@code max(chunkSize * 2, 1200)}）切出语义完整的父块，
     * 再将每个父块按细粒度小窗口（{@code clamp(chunkSize / 2, 150, 400)}）切分为子块用于精准建索。
     *
     * @param text         文档全文
     * @param chunkSize    基准块大小配置
     * @param chunkOverlap 重叠字符数配置
     * @return 父子映射切片列表
     */
    public List<ParentChildChunk> chunkParentChild(String text, int chunkSize, int chunkOverlap) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        int parentSize = Math.max(chunkSize * 2, 1200);
        int parentOverlap = Math.min(Math.max(chunkOverlap, 120), parentSize / 4);
        int childSize = Math.max(150, Math.min(chunkSize / 2, 400));
        int childOverlap = Math.min(Math.max(chunkOverlap / 2, 40), childSize / 3);

        List<String> parents = chunkRecursively(text, parentSize, parentOverlap);
        List<ParentChildChunk> result = new ArrayList<>();
        for (int pIdx = 0; pIdx < parents.size(); pIdx++) {
            String parentText = parents.get(pIdx);
            List<String> children = chunkRecursively(parentText, childSize, childOverlap);
            if (children.isEmpty()) {
                result.add(new ParentChildChunk(pIdx, parentText, parentText));
            } else {
                for (String child : children) {
                    result.add(new ParentChildChunk(pIdx, parentText, child));
                }
            }
        }
        return result;
    }

    /**
     * 兼容旧签名的默认递归切分方法。
     */
    public List<String> chunkText(String text, int chunkSize, int chunkOverlap) {
        return chunkText(text, "RECURSIVE", chunkSize, chunkOverlap, null);
    }

    /**
     * 策略 1：递归语义分块（优先保留段落与完整句子，再按目标窗口合并并附加平滑重叠）。
     */
    private List<String> chunkRecursively(String text, int chunkSize, int chunkOverlap) {
        List<String> atomicPieces = recursiveSplit(text, chunkSize, 0);
        return mergeWithOverlap(atomicPieces, chunkSize, chunkOverlap);
    }

    private List<String> recursiveSplit(String segment, int maxSize, int sepIndex) {
        String trimmed = segment.trim();
        if (trimmed.isEmpty()) {
            return List.of();
        }
        if (trimmed.length() <= maxSize || sepIndex >= RECURSIVE_SEPARATORS.size()) {
            return trimmed.length() <= maxSize ? List.of(trimmed) : chunkByFixedWindow(trimmed, maxSize, 0);
        }

        String sep = RECURSIVE_SEPARATORS.get(sepIndex);
        String[] parts = splitKeepingDelimiter(trimmed, sep);
        if (parts.length <= 1) {
            return recursiveSplit(trimmed, maxSize, sepIndex + 1);
        }

        List<String> result = new ArrayList<>();
        for (String part : parts) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            if (p.length() <= maxSize) {
                result.add(p);
            } else {
                result.addAll(recursiveSplit(p, maxSize, sepIndex + 1));
            }
        }
        return result;
    }

    /**
     * 策略 2：Markdown 标题结构分块（保留标题上下文路径，避免撕裂代码块）。
     */
    private List<String> chunkByMarkdownHeadings(String text, int chunkSize, int chunkOverlap) {
        String[] lines = text.split("\n", -1);
        Deque<String[]> headingStack = new ArrayDeque<>(); // [level, title]
        StringBuilder currentSection = new StringBuilder();
        List<String> finalChunks = new ArrayList<>();
        boolean inCodeFence = false;

        for (String line : lines) {
            if (line.trim().startsWith("```")) {
                inCodeFence = !inCodeFence;
                currentSection.append(line).append("\n");
                continue;
            }
            if (!inCodeFence) {
                Matcher matcher = MD_HEADING_PATTERN.matcher(line.trim());
                if (matcher.matches()) {
                    // 先把上一个标题区间落片
                    flushMarkdownSection(headingStack, currentSection.toString(), chunkSize, chunkOverlap, finalChunks);
                    currentSection.setLength(0);

                    int level = matcher.group(1).length();
                    String title = matcher.group(2).trim();
                    while (!headingStack.isEmpty() && Integer.parseInt(headingStack.peekLast()[0]) >= level) {
                        headingStack.pollLast();
                    }
                    headingStack.addLast(new String[]{String.valueOf(level), title});
                    continue;
                }
            }
            currentSection.append(line).append("\n");
        }
        flushMarkdownSection(headingStack, currentSection.toString(), chunkSize, chunkOverlap, finalChunks);
        return finalChunks.isEmpty() ? chunkRecursively(text, chunkSize, chunkOverlap) : finalChunks;
    }

    private void flushMarkdownSection(Deque<String[]> headingStack, String body, int chunkSize, int chunkOverlap, List<String> out) {
        String trimmedBody = body.trim();
        if (trimmedBody.isEmpty()) {
            return;
        }
        String breadcrumb = headingStack.isEmpty()
                ? ""
                : headingStack.stream().map(h -> h[1]).reduce((a, b) -> a + " > " + b).orElse("");
        String prefix = breadcrumb.isEmpty() ? "" : "【" + breadcrumb + "】\n";
        int bodyLimit = Math.max(120, chunkSize - prefix.length());

        if (trimmedBody.length() <= bodyLimit) {
            out.add(prefix + trimmedBody);
        } else {
            List<String> subChunks = chunkRecursively(trimmedBody, bodyLimit, Math.min(chunkOverlap, bodyLimit / 3));
            for (String sub : subChunks) {
                out.add(prefix + sub);
            }
        }
    }

    /**
     * 策略 3：按空行段落或自定义分隔符切分。
     */
    private List<String> chunkByParagraphOrDelimiter(String text, int chunkSize, int chunkOverlap, String customDelimiter) {
        String rawDelim = (customDelimiter == null || customDelimiter.isEmpty()) ? "\n\n" : unescapeDelimiter(customDelimiter);
        String[] parts = text.split(Pattern.quote(rawDelim));
        List<String> pieces = new ArrayList<>();
        for (String part : parts) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            if (p.length() <= chunkSize) {
                pieces.add(p);
            } else {
                pieces.addAll(chunkRecursively(p, chunkSize, chunkOverlap));
            }
        }
        return mergeWithOverlap(pieces, chunkSize, chunkOverlap);
    }

    /**
     * 策略 4：固定字符滑窗切分。
     */
    private List<String> chunkByFixedWindow(String text, int chunkSize, int chunkOverlap) {
        List<String> chunks = new ArrayList<>();
        int start = 0;
        int len = text.length();
        while (start < len) {
            int end = Math.min(len, start + chunkSize);
            String piece = text.substring(start, end).trim();
            if (!piece.isEmpty()) {
                chunks.add(piece);
            }
            if (end >= len) break;
            start = Math.max(end - chunkOverlap, start + 1);
        }
        return chunks;
    }

    /**
     * 将细粒度语义段合并到接近 {@code chunkSize}，并在相邻块之间保留尾部重叠上下文。
     */
    private List<String> mergeWithOverlap(List<String> pieces, int chunkSize, int chunkOverlap) {
        List<String> merged = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String piece : pieces) {
            if (current.isEmpty()) {
                current.append(piece);
            } else if (current.length() + 1 + piece.length() <= chunkSize) {
                current.append("\n").append(piece);
            } else {
                String completed = current.toString().trim();
                if (!completed.isEmpty()) {
                    merged.add(completed);
                }
                current.setLength(0);
                // 保留上一块尾部的重叠字符以防止跨块语义断裂
                if (chunkOverlap > 0 && !completed.isEmpty()) {
                    String tail = completed.length() > chunkOverlap
                            ? completed.substring(completed.length() - chunkOverlap)
                            : completed;
                    if (tail.length() + 1 + piece.length() <= chunkSize + chunkOverlap) {
                        current.append(tail).append("\n");
                    }
                }
                current.append(piece);
            }
        }
        String last = current.toString().trim();
        if (!last.isEmpty()) {
            merged.add(last);
        }
        return merged;
    }

    private String[] splitKeepingDelimiter(String text, String sep) {
        List<String> parts = new ArrayList<>();
        int from = 0;
        int idx;
        while ((idx = text.indexOf(sep, from)) >= 0) {
            int end = idx + sep.length();
            parts.add(text.substring(from, end));
            from = end;
        }
        if (from < text.length()) {
            parts.add(text.substring(from));
        }
        return parts.toArray(new String[0]);
    }

    private String unescapeDelimiter(String raw) {
        return raw.replace("\\n", "\n").replace("\\t", "\t");
    }

    private String normalizeWhitespace(String input) {
        if (input == null) {
            return "";
        }
        return input.replace("\r\n", "\n")
                .replace("\r", "\n")
                .replaceAll("[ \\t]+\n", "\n")
                .replaceAll("\n{3,}", "\n\n")
                .trim();
    }
}
