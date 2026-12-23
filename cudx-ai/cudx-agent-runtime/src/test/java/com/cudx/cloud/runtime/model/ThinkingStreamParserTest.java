package com.cudx.cloud.runtime.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link ThinkingStreamParser} 跨分片思考标签分离与流中断刷出恢复单元测试。
 */
class ThinkingStreamParserTest {

    @Test
    @DisplayName("标准 <think>...</think> 标签被任意切分在多个分片中时，准确分离思考与正文并去除前导换行")
    void accept_handlesFragmentedXmlThinkTags() {
        StringBuilder thinking = new StringBuilder();
        StringBuilder answer = new StringBuilder();
        ThinkingStreamParser parser = new ThinkingStreamParser(thinking::append, answer::append);

        parser.accept("  <");
        parser.accept("thi");
        parser.accept("nk>第一步分析");
        parser.accept("；第二步验证</th");
        parser.accept("ink>\r\n\n最终答复内容");
        parser.accept("补充。");
        parser.flush();

        assertEquals("第一步分析；第二步验证", thinking.toString());
        assertEquals("最终答复内容补充。", answer.toString());
    }

    @Test
    @DisplayName("兼容 GGUF 模板简写 think\\n...</think> 格式")
    void accept_handlesPlainThinkPrefix() {
        StringBuilder thinking = new StringBuilder();
        StringBuilder answer = new StringBuilder();
        ThinkingStreamParser parser = new ThinkingStreamParser(thinking::append, answer::append);

        parser.accept("think");
        parser.accept("\n推理中...</think>\n回答");
        parser.flush();

        assertEquals("推理中...", thinking.toString());
        assertEquals("回答", answer.toString());
    }

    @Test
    @DisplayName("无思考标签的普通流式输出直接透传为正文")
    void accept_passesPlainTextDirectlyToAnswer() {
        StringBuilder thinking = new StringBuilder();
        StringBuilder answer = new StringBuilder();
        ThinkingStreamParser parser = new ThinkingStreamParser(thinking::append, answer::append);

        parser.accept("你好，");
        parser.accept("我是助手。");
        parser.flush();

        assertEquals("", thinking.toString());
        assertEquals("你好，我是助手。", answer.toString());
    }

    @Test
    @DisplayName("流中途异常中断未出现闭合 </think> 时，flush 刷出缓冲区残余思考不丢失")
    void flush_recoversBufferedThinkingOnPrematureStreamTermination() {
        StringBuilder thinking = new StringBuilder();
        StringBuilder answer = new StringBuilder();
        ThinkingStreamParser parser = new ThinkingStreamParser(thinking::append, answer::append);

        parser.accept("<think>思考到一半");
        parser.flush();

        assertEquals("思考到一半", thinking.toString());
        assertEquals("", answer.toString());
    }
}
