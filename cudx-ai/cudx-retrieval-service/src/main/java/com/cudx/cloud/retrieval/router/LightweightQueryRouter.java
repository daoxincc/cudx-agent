package com.cudx.cloud.retrieval.router;

import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.enums.QueryIntent;
import com.cudx.cloud.retrieval.enums.RagPipelineStage;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.model.RetrievalContext;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 轻量级零额外延迟查询路由与改写器（默认路由实现）。
 * <p>
 * <ul>
 *     <li>严格尊重显式单路消融模式（如纯向量 {@code 1.0/0.0} 或纯词法 {@code 0.0/1.0}），不篡改单路配置；</li>
 *     <li>识别极短词/编码/代码标识符查询，自动适度上调关键词权重（{@code 0.55/0.45}）；</li>
 *     <li>识别非问答长文本（续写/摘要/查重），保留原长文本不拆子句并尊重显式精排开关；</li>
 *     <li>识别复合多跳并列问句，拆解为 2~3 个原子子查询并发召回，强化跨文档全证据覆盖。</li>
 * </ul>
 */
@Component
public class LightweightQueryRouter implements QueryRouter {

    private static final Pattern CODE_OR_MODEL_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_./:-]{2,32}$");
    private static final Pattern QA_CUE_PATTERN = Pattern.compile(
            "[?？]|^(?:请问|什么是|如何|怎么|为什么|哪些|谁|何时|多少|是否|能否|请核查|请介绍|请解释)|(?:是什么|怎么办|有哪些|多少钱|多少|如何|为何|吗|呢)[?？。!！]?$");
    private static final Pattern MULTI_HOP_CONNECTOR_PATTERN = Pattern.compile(
            "(?:同时[，,]?|并且|以及|分别|对比|比较|和.{1,20}的区别|；|;)");
    private static final Pattern SUB_CLAUSE_SPLIT_PATTERN = Pattern.compile(
            "(?:[?？]+\\s*|[；;]+\\s*|(?<=\\S)[，,]\\s*(?:同时|并且|请问|以及|而|另外))");

    @Override
    public String code() {
        return RagConstants.ROUTER_LIGHTWEIGHT;
    }

    @Override
    public QueryRoutePlan route(RetrievalContext context) {
        String rawQuery = context.query() != null ? context.query().trim() : "";
        KbRetrievalConfig cfg = context.retrievalConfig() != null ? context.retrievalConfig() : KbRetrievalConfig.defaults();
        double vecW = cfg.resolvedVectorWeight();
        double kwW = cfg.resolvedKeywordWeight();
        boolean singleChannelOverride = (vecW == 0.0 || kwW == 0.0);

        if (rawQuery.isEmpty()) {
            return new QueryRoutePlan(QueryIntent.STANDARD_QA, List.of(""), vecW, kwW, false, "空查询保持默认配置");
        }

        // 1. 精确编码/标识符或自然语言极短词查询（编码强词法倾斜，自然语言短词保持语义主导防大库词法噪声）
        int effectiveChars = countEffectiveChars(rawQuery);
        boolean isCodeOrId = CODE_OR_MODEL_ID_PATTERN.matcher(rawQuery).matches();
        boolean isShortNatural = effectiveChars <= RagConstants.SHORT_QUERY_MAX_EFFECTIVE_CHARS;
        if (isCodeOrId || isShortNatural) {
            double defaultVec = isCodeOrId ? RagConstants.CODE_KEYWORD_VECTOR_WEIGHT : RagConstants.SHORT_KEYWORD_VECTOR_WEIGHT;
            double defaultKw = isCodeOrId ? RagConstants.CODE_KEYWORD_LEXICAL_WEIGHT : RagConstants.SHORT_KEYWORD_LEXICAL_WEIGHT;
            double targetVec = singleChannelOverride ? vecW : defaultVec;
            double targetKw = singleChannelOverride ? kwW : defaultKw;
            String reason = isCodeOrId
                    ? "精确编码/标识符查询：已强化词法权重以提升字面精确命中"
                    : "自然语言短词查询：采用语义主导与适度词法辅助权重以兼顾大库抗干扰";
            return new QueryRoutePlan(
                    QueryIntent.SHORT_KEYWORD,
                    List.of(rawQuery),
                    targetVec,
                    targetKw,
                    false,
                    reason
            );
        }

        // 2. 非问答长文本（续写导语/长摘要/文档查重）：不拆子句，同时尊重调用方与知识库的精排开关
        if (rawQuery.length() >= RagConstants.NON_QA_LONG_PASSAGE_MIN_CHARS && !isQuestionLike(rawQuery)) {
            return new QueryRoutePlan(
                    QueryIntent.NON_QA_LONG_PASSAGE,
                    List.of(rawQuery),
                    vecW,
                    kwW,
                    false,
                    "非问答长段落检索：保持完整上下文并遵循显式精排策略"
            );
        }

        // 3. 复合多跳/多子句并列问句拆解
        if (rawQuery.length() >= RagConstants.COMPLEX_QUERY_MIN_CHARS && isComplexMultiHop(rawQuery)) {
            List<String> decomposed = decomposeQuery(rawQuery);
            if (decomposed.size() > 1) {
                return new QueryRoutePlan(
                        QueryIntent.COMPLEX_MULTI_HOP,
                        decomposed,
                        vecW,
                        kwW,
                        false,
                        "复合多跳问句：已拆解为 " + decomposed.size() + " 路子查询并发召回"
                );
            }
        }

        // 4. 标准自然语言问答
        return new QueryRoutePlan(
                QueryIntent.STANDARD_QA,
                List.of(rawQuery),
                vecW,
                kwW,
                false,
                "标准问答：保持默认混合检索与精排策略"
        );
    }

    @Override
    public RagCapabilityDescriptor describe() {
        return new RagCapabilityDescriptor(
                RagPipelineStage.ROUTER.name(),
                code(),
                "轻量查询路由与复合拆解器",
                "自动识别短词编码、非问答长段落与复合多跳问句，动态调整权重、精排开关与多路子查询拆解",
                true,
                Map.of(
                        "shortQueryMaxChars", RagConstants.SHORT_QUERY_MAX_EFFECTIVE_CHARS,
                        "nonQaLongMinChars", RagConstants.NON_QA_LONG_PASSAGE_MIN_CHARS,
                        "maxSubQueries", RagConstants.MAX_DECOMPOSED_SUB_QUERIES
                )
        );
    }

    /**
     * 判断文本是否具有明确提问意图（含问号或常见疑问引导词）。
     *
     * @param query 待判定查询文本
     * @return 具有提问意图返回 {@code true}，否则返回 {@code false}
     */
    private boolean isQuestionLike(String query) {
        return QA_CUE_PATTERN.matcher(query).find();
    }

    /**
     * 判断查询是否包含多问句或明显多跳并列连接特征。
     *
     * @param query 待判定查询文本
     * @return 属于复合多跳问句返回 {@code true}，否则返回 {@code false}
     */
    private boolean isComplexMultiHop(String query) {
        long qMarks = query.chars().filter(ch -> ch == '?' || ch == '？').count();
        if (qMarks >= 2) {
            return true;
        }
        return MULTI_HOP_CONNECTOR_PATTERN.matcher(query).find();
    }

    /**
     * 将复合多跳问句拆解为「原问句 + 关键原子子句」（最多 {@value RagConstants#MAX_DECOMPOSED_SUB_QUERIES} 条）。
     *
     * @param rawQuery 原始复合问句
     * @return 拆解后的子查询列表（始终包含原问句）
     */
    private List<String> decomposeQuery(String rawQuery) {
        Set<String> unique = new LinkedHashSet<>();
        unique.add(rawQuery);
        String[] parts = SUB_CLAUSE_SPLIT_PATTERN.split(rawQuery);
        List<String> subClauses = new ArrayList<>();
        for (String part : parts) {
            String cleaned = trimClausePunctuation(part);
            if (cleaned.length() >= 8 && !cleaned.equals(rawQuery)) {
                subClauses.add(cleaned);
            }
        }
        if (subClauses.size() < 2) {
            return List.of(rawQuery);
        }
        for (String clause : subClauses) {
            if (unique.size() >= RagConstants.MAX_DECOMPOSED_SUB_QUERIES) {
                break;
            }
            unique.add(clause);
        }
        return List.copyOf(unique);
    }

    /**
     * 线性时间去除子句首尾常见中英文标点与空白，避免正则回溯与优先级歧义。
     *
     * @param text 待裁切子句文本
     * @return 去除首尾空白与标点后的文本
     */
    private String trimClausePunctuation(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        int start = 0;
        int end = text.length();
        while (start < end && isClauseTrimChar(text.charAt(start))) {
            start++;
        }
        while (end > start && isClauseTrimChar(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(start, end);
    }

    /**
     * 判断字符是否为分句首尾需要裁切掉的空白或标点字符。
     *
     * @param ch 待检测字符
     * @return 是否应被裁切
     */
    private boolean isClauseTrimChar(char ch) {
        return Character.isWhitespace(ch) || ch == '，' || ch == ',' || ch == '。' || ch == '；' || ch == ';';
    }

    /**
     * 统计有效字母/数字/汉字字符数量。
     *
     * @param text 待统计文本
     * @return 有效字符总数
     */
    private int countEffectiveChars(String text) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (Character.isLetterOrDigit(text.charAt(i))) {
                count++;
            }
        }
        return count;
    }
}
