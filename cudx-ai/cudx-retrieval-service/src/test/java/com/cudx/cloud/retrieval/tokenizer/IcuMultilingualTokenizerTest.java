package com.cudx.cloud.retrieval.tokenizer;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link IcuMultilingualTokenizer} 多语言分词与查询表达式构造单元测试。
 */
class IcuMultilingualTokenizerTest {

    private final IcuMultilingualTokenizer tokenizer = new IcuMultilingualTokenizer();

    @Test
    void shouldTokenizeMultilingualMixedTextAndCodeIdentifiers() {
        String text = "差旅报销标准与 UserContextHolder（v2.1）および日本語テスト 한국어";
        List<String> tokens = tokenizer.tokenize(text);

        assertThat(tokens)
                .isNotEmpty()
                .contains("usercontextholder", "user", "context", "holder");
        String tsInput = tokenizer.toTsVectorInput(text);
        assertThat(tsInput).contains(" ").contains("user").contains("context");
    }

    @Test
    void shouldBuildFaultTolerantOrTsQueryAndFilterStopWords() {
        String query = "请问差旅报销的住宿标准是什么？(ERR_5002!)";
        String expr = tokenizer.toTsQueryExpression(query);

        assertThat(expr).contains(" | ");
        assertThat(expr).doesNotContain("请问").doesNotContain("是什么");
        assertThat(expr).doesNotContain("?").doesNotContain("!").doesNotContain("(");
        assertThat(expr).contains("err_5002");
    }

    @Test
    void shouldEstimateTokensForChineseAndEnglishText() {
        int zhTokens = tokenizer.estimateTokens("企业知识库混合检索优化方案");
        int enTokens = tokenizer.estimateTokens("Enterprise hybrid retrieval architecture");

        assertThat(zhTokens).isGreaterThan(8);
        assertThat(enTokens).isGreaterThan(5);
        assertThat(tokenizer.estimateTokens("   ")).isZero();
    }
}
