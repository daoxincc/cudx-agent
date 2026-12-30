package com.cudx.cloud.runtime.model;

import java.util.function.Consumer;

/**
 * 流式思考过程（Thinking / Reasoning）标签分离解析器。
 * <p>
 * 兼容以下推理模型常见输出格式，并支持标签被任意切分在多个流式分片（Chunk）中的场景：
 * <ul>
 *     <li>标准标签格式：{@code <think>...</think>}（DeepSeek-R1、Qwen3 等）</li>
 *     <li>GGUF 模板简写格式：{@code think\n...</think>}（部分 Ollama 量化模型模板）</li>
 *     <li>无思考标签的普通对话输出（直接透传为正文）</li>
 * </ul>
 */
public class ThinkingStreamParser {

    private static final String OPEN_TAG_XML = "<think>";
    private static final String OPEN_TAG_PLAIN_LF = "think\n";
    private static final String OPEN_TAG_PLAIN_CRLF = "think\r\n";
    private static final String CLOSE_TAG = "</think>";

    /** 解析器当前所处阶段 */
    private enum State {
        /** 正在探测流开头是否包含思考起始标签 */
        DETECTING_START,
        /** 处于思考内容区间，等待结束标签 </think> */
        IN_THINKING,
        /** 已进入最终回复正文区间 */
        IN_ANSWER
    }

    private State state = State.DETECTING_START;
    private final StringBuilder buffer = new StringBuilder();
    /** 刚结束思考块后，用于过滤紧贴在 </think> 后的多余空白换行 */
    private boolean trimLeadingNewlinesInAnswer = false;

    private final Consumer<String> onThinking;
    private final Consumer<String> onAnswer;

    /**
     * 创建流式思考解析器。
     *
     * @param onThinking 收到思考过程增量片段时的回调
     * @param onAnswer   收到最终回复正文增量片段时的回调
     */
    public ThinkingStreamParser(Consumer<String> onThinking, Consumer<String> onAnswer) {
        this.onThinking = onThinking;
        this.onAnswer = onAnswer;
    }

    /**
     * 喂入一段模型流式输出的原始文本片段。
     *
     * @param chunk 原始文本增量（为空时忽略）
     */
    public void accept(String chunk) {
        if (chunk == null || chunk.isEmpty()) {
            return;
        }
        if (state == State.IN_ANSWER) {
            emitAnswer(chunk);
            return;
        }
        buffer.append(chunk);
        processBuffer();
    }

    /**
     * 在流式响应结束时调用，将缓冲区中残留的未输出内容全部刷出。
     */
    public void flush() {
        if (buffer.isEmpty()) {
            return;
        }
        String remaining = buffer.toString();
        buffer.setLength(0);
        if (state == State.IN_THINKING) {
            onThinking.accept(remaining);
        } else {
            emitAnswer(remaining);
        }
    }

    /**
     * 驱动状态机消费当前缓冲区内容。
     */
    private void processBuffer() {
        if (state == State.DETECTING_START) {
            String current = buffer.toString();
            // 忽略最开头的纯空白字符后再判断起始标签
            int firstNonSpace = 0;
            while (firstNonSpace < current.length() && Character.isWhitespace(current.charAt(firstNonSpace))) {
                firstNonSpace++;
            }
            if (firstNonSpace == current.length()) {
                // 目前全是空白，继续等待后续分片
                return;
            }
            String trimmed = current.substring(firstNonSpace);
            String matchedOpenTag = matchOpenTag(trimmed);
            if (matchedOpenTag != null) {
                // 命中思考起始标签：剥离标签并切换至思考阶段
                String afterOpen = trimmed.substring(matchedOpenTag.length());
                buffer.setLength(0);
                buffer.append(afterOpen);
                state = State.IN_THINKING;
                processThinkingBuffer();
                return;
            }
            if (isPotentialOpenTagPrefix(trimmed)) {
                // 仍可能是起始标签的前缀（例如只收到了 "<" 或 "think"），等待下一个分片确认
                return;
            }
            // 确认不是思考块，直接按普通正文刷出并进入正文阶段
            buffer.setLength(0);
            state = State.IN_ANSWER;
            emitAnswer(current);
            return;
        }

        if (state == State.IN_THINKING) {
            processThinkingBuffer();
        }
    }

    /**
     * 在思考区间内查找结束标签 {@code </think>}，并实时流式吐出安全前缀。
     */
    private void processThinkingBuffer() {
        int closeIdx = buffer.indexOf(CLOSE_TAG);
        if (closeIdx >= 0) {
            String thinkingPart = buffer.substring(0, closeIdx);
            if (!thinkingPart.isEmpty()) {
                onThinking.accept(thinkingPart);
            }
            String afterClose = buffer.substring(closeIdx + CLOSE_TAG.length());
            buffer.setLength(0);
            state = State.IN_ANSWER;
            trimLeadingNewlinesInAnswer = true;
            if (!afterClose.isEmpty()) {
                emitAnswer(afterClose);
            }
            return;
        }
        // 保留最多 (CLOSE_TAG.length() - 1) 个字符作为跨分片前瞻窗口，其余立即输出
        int safeLen = buffer.length() - (CLOSE_TAG.length() - 1);
        if (safeLen > 0) {
            String safeChunk = buffer.substring(0, safeLen);
            buffer.delete(0, safeLen);
            onThinking.accept(safeChunk);
        }
    }

    /**
     * 输出正文片段，并在刚退出思考块时自动去除前导换行。
     *
     * @param text 待输出的正文片段
     */
    private void emitAnswer(String text) {
        String out = text;
        if (trimLeadingNewlinesInAnswer) {
            int i = 0;
            while (i < out.length() && (out.charAt(i) == '\r' || out.charAt(i) == '\n')) {
                i++;
            }
            out = out.substring(i);
            if (!out.isEmpty()) {
                trimLeadingNewlinesInAnswer = false;
            }
        }
        if (!out.isEmpty()) {
            onAnswer.accept(out);
        }
    }

    /**
     * 判断去除前导空白后的文本是否以支持的思考起始标签开头。
     *
     * @param trimmed 去除前导空白后的文本
     * @return 命中的起始标签字符串；未命中返回 null
     */
    private String matchOpenTag(String trimmed) {
        if (trimmed.startsWith(OPEN_TAG_XML)) {
            return OPEN_TAG_XML;
        }
        if (trimmed.startsWith(OPEN_TAG_PLAIN_CRLF)) {
            return OPEN_TAG_PLAIN_CRLF;
        }
        if (trimmed.startsWith(OPEN_TAG_PLAIN_LF)) {
            return OPEN_TAG_PLAIN_LF;
        }
        return null;
    }

    /**
     * 判断去除前导空白后的文本是否仍可能是某个思考起始标签的前缀。
     *
     * @param trimmed 去除前导空白后的文本
     * @return 若可能是起始标签前缀则返回 true，否则返回 false
     */
    private boolean isPotentialOpenTagPrefix(String trimmed) {
        return OPEN_TAG_XML.startsWith(trimmed)
                || OPEN_TAG_PLAIN_LF.startsWith(trimmed)
                || OPEN_TAG_PLAIN_CRLF.startsWith(trimmed);
    }
}
