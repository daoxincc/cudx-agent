package com.cudx.cloud.retrieval.chunker;

import com.cudx.cloud.retrieval.constant.RagConstants;

import java.util.ArrayList;
import java.util.List;

/**
 * 切片策略通用文本分割、重叠合并与表格保护工具类。
 */
public final class TextSplitSupport {

    private static final List<String> RECURSIVE_SEPARATORS = List.of(
            "\n\n", "\n", "。", "！", "？", ". ", "! ", "? ", "；", ";", "，", ", "
    );

    /** 禁止外部实例化工具类。 */
    private TextSplitSupport() {
    }

    /**
     * 归一化安全的切片大小。
     *
     * @param chunkSize 原始配置大小
     * @return 不低于最小阈值的安全切片大小
     */
    public static int safeChunkSize(int chunkSize) {
        return Math.max(RagConstants.MIN_CHUNK_SIZE, chunkSize);
    }

    /**
     * 归一化安全的相邻切片重叠长度（不超过切片大小的一半）。
     *
     * @param chunkOverlap 原始重叠长度
     * @param safeSize     安全切片大小
     * @return 安全重叠长度
     */
    public static int safeOverlap(int chunkOverlap, int safeSize) {
        return Math.max(0, Math.min(chunkOverlap, safeSize / 2));
    }

    /**
     * 递归语义切分并在相邻切片之间附加平滑重叠。
     *
     * @param text         待切分文本
     * @param chunkSize    目标块大小
     * @param chunkOverlap 重叠长度
     * @return 切分后的非空片段列表
     */
    public static List<String> chunkRecursively(String text, int chunkSize, int chunkOverlap) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        int safeSize = safeChunkSize(chunkSize);
        int safeOverlap = safeOverlap(chunkOverlap, safeSize);
        List<String> atomicPieces = recursiveSplit(text, safeSize, 0);
        return mergeWithOverlap(atomicPieces, safeSize, safeOverlap);
    }

    /**
     * 固定字符滑窗切分。
     *
     * @param text         待切分文本
     * @param chunkSize    目标块大小
     * @param chunkOverlap 重叠长度
     * @return 切分后的非空片段列表
     */
    public static List<String> chunkByFixedWindow(String text, int chunkSize, int chunkOverlap) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        int safeSize = safeChunkSize(chunkSize);
        int safeOverlap = safeOverlap(chunkOverlap, safeSize);
        List<String> chunks = new ArrayList<>();
        int start = 0;
        int len = text.length();
        while (start < len) {
            int end = Math.min(len, start + safeSize);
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

    /**
     * 按行切分超长 Markdown 表格，并为每个子表格切片自动复写表头与分隔线，避免跨块丢表头。
     *
     * @param tableMarkdown   原始 Markdown 表格文本
     * @param maxSize         单片最大字符数
     * @param preserveHeader  是否自动复写表头
     * @return 保留完整表头的表格切片列表
     */
    public static List<String> splitMarkdownTablePreservingHeader(String tableMarkdown, int maxSize, boolean preserveHeader) {
        if (tableMarkdown == null || tableMarkdown.isBlank()) {
            return List.of();
        }
        if (tableMarkdown.length() <= maxSize) {
            return List.of(tableMarkdown.trim());
        }
        String[] lines = tableMarkdown.split("\n");
        if (lines.length <= 2 || !preserveHeader) {
            return chunkRecursively(tableMarkdown, maxSize, 0);
        }
        String headerBlock = lines[0] + "\n" + lines[1];
        List<String> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder(headerBlock);
        int dataRowCount = 0;
        for (int i = 2; i < lines.length; i++) {
            String row = lines[i];
            if (dataRowCount > 0 && current.length() + 1 + row.length() > maxSize) {
                chunks.add(current.toString().trim());
                current = new StringBuilder(headerBlock);
                dataRowCount = 0;
            }
            current.append('\n').append(row);
            dataRowCount++;
        }
        if (dataRowCount > 0) {
            chunks.add(current.toString().trim());
        }
        return chunks.isEmpty() ? List.of(tableMarkdown.trim()) : chunks;
    }

    /**
     * 将细粒度文本段合并到目标窗口大小，并在相邻切片间保留尾部重叠上下文。
     *
     * @param pieces       细粒度文本片段列表
     * @param chunkSize    目标块大小
     * @param chunkOverlap 重叠长度
     * @return 合并后的切片列表
     */
    public static List<String> mergeWithOverlap(List<String> pieces, int chunkSize, int chunkOverlap) {
        List<String> merged = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String piece : pieces) {
            if (piece == null || piece.isBlank()) {
                continue;
            }
            if (current.isEmpty()) {
                current.append(piece);
            } else if (current.length() + 1 + piece.length() <= chunkSize) {
                current.append('\n').append(piece);
            } else {
                String completed = current.toString().trim();
                if (!completed.isEmpty()) {
                    merged.add(completed);
                }
                current.setLength(0);
                if (chunkOverlap > 0 && !completed.isEmpty()) {
                    String tail = completed.length() > chunkOverlap
                            ? completed.substring(completed.length() - chunkOverlap)
                            : completed;
                    if (tail.length() + 1 + piece.length() <= chunkSize + chunkOverlap) {
                        current.append(tail).append('\n');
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

    /**
     * 按分隔符优先级逐层递归切分超长文本段。
     *
     * @param segment  待切分的文本段
     * @param maxSize  单片最大字符数
     * @param sepIndex 当前尝试的分隔符优先级索引
     * @return 切分后的非空片段列表
     */
    private static List<String> recursiveSplit(String segment, int maxSize, int sepIndex) {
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
            if (p.isEmpty()) {
                continue;
            }
            if (p.length() <= maxSize) {
                result.add(p);
            } else {
                result.addAll(recursiveSplit(p, maxSize, sepIndex + 1));
            }
        }
        return result;
    }

    /**
     * 按分隔符切分文本并保留分隔符在对应前段末尾以维持标点完整。
     *
     * @param text 待切分文本
     * @param sep  分隔符字符串
     * @return 保留末尾分隔符的文本段数组
     */
    private static String[] splitKeepingDelimiter(String text, String sep) {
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
}
