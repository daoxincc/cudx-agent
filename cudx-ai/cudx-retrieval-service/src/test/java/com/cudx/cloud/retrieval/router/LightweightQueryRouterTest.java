package com.cudx.cloud.retrieval.router;

import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.enums.QueryIntent;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.model.RetrievalContext;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 轻量查询路由与复合问题拆解器单元测试。
 */
class LightweightQueryRouterTest {

    private final LightweightQueryRouter router = new LightweightQueryRouter();

    @Test
    void shouldBoostLexicalWeightForShortKeywordAndCodeQueries() {
        // 自然语言短词：语义主导 + 适度词法辅助
        QueryRouter.QueryRoutePlan plan = router.route(buildContext("无线耳机", KbRetrievalConfig.defaults()));
        assertThat(plan.intent()).isEqualTo(QueryIntent.SHORT_KEYWORD);
        assertThat(plan.effectiveVectorWeight()).isEqualTo(RagConstants.SHORT_KEYWORD_VECTOR_WEIGHT);
        assertThat(plan.effectiveKeywordWeight()).isEqualTo(RagConstants.SHORT_KEYWORD_LEXICAL_WEIGHT);
        assertThat(plan.skipRerank()).isFalse();

        // 精确编码/标识符：强词法精确匹配倾斜
        QueryRouter.QueryRoutePlan codePlan = router.route(buildContext("QB-9900", KbRetrievalConfig.defaults()));
        assertThat(codePlan.intent()).isEqualTo(QueryIntent.SHORT_KEYWORD);
        assertThat(codePlan.effectiveVectorWeight()).isEqualTo(RagConstants.CODE_KEYWORD_VECTOR_WEIGHT);
        assertThat(codePlan.effectiveKeywordWeight()).isEqualTo(RagConstants.CODE_KEYWORD_LEXICAL_WEIGHT);

        // 显式纯向量单路消融时不得篡改权重
        QueryRouter.QueryRoutePlan vecOnly = router.route(
                buildContext("QB-9900", new KbRetrievalConfig(1.0, 0.0, 0.0, 0, false))
        );
        assertThat(vecOnly.intent()).isEqualTo(QueryIntent.SHORT_KEYWORD);
        assertThat(vecOnly.effectiveVectorWeight()).isEqualTo(1.0);
        assertThat(vecOnly.effectiveKeywordWeight()).isEqualTo(0.0);
    }

    @Test
    void shouldKeepRerankEnabledForNonQaLongPassageContinuation() {
        String longNewsLead = "2023年7月20日，应急管理部、财政部联合下发关于印发《因灾倒塌、损坏住房恢复重建救助工作规范》的通知，"
                + "进一步规范因灾倒塌、损坏住房恢复重建救助相关工作。规范明确了倒损住房恢复重建救助工作的责任主体和资金管理方式，"
                + "要求各地建立健全灾情台账与分户核查制度，加强信息公开与社会监督，确保受灾群众基本住房安全得到切实保障。";
        QueryRouter.QueryRoutePlan plan = router.route(buildContext(longNewsLead, KbRetrievalConfig.defaults()));
        assertThat(plan.intent()).isEqualTo(QueryIntent.NON_QA_LONG_PASSAGE);
        assertThat(plan.skipRerank()).isFalse();
        assertThat(plan.subQueries()).hasSize(1);
    }

    @Test
    void shouldDecomposeComplexMultiHopQuestionIntoSubQueries() {
        String multiHop = "在启明行动中，国家卫健委推广了哪些防控儿童青少年近视的核心知识，同时医疗机构和家长分别应承担哪些具体角色？";
        QueryRouter.QueryRoutePlan plan = router.route(buildContext(multiHop, KbRetrievalConfig.defaults()));
        assertThat(plan.intent()).isEqualTo(QueryIntent.COMPLEX_MULTI_HOP);
        assertThat(plan.skipRerank()).isFalse();
        assertThat(plan.subQueries()).hasSizeGreaterThanOrEqualTo(2);
        assertThat(plan.subQueries().getFirst()).isEqualTo(multiHop);
    }

    @Test
    void shouldKeepDefaultRouteForStandardQa() {
        String stdQa = "PostgreSQL 18 在本项目中的主键生成规范是什么？";
        QueryRouter.QueryRoutePlan plan = router.route(buildContext(stdQa, KbRetrievalConfig.defaults()));
        assertThat(plan.intent()).isEqualTo(QueryIntent.STANDARD_QA);
        assertThat(plan.skipRerank()).isFalse();
        assertThat(plan.subQueries()).containsExactly(stdQa);
    }

    private RetrievalContext buildContext(String query, KbRetrievalConfig cfg) {
        return new RetrievalContext(
                null, query, List.of(), List.of(), null, Map.of(), Map.of(), cfg,
                10, 30, true, null, null
        );
    }
}
