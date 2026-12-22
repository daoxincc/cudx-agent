package com.cudx.cloud.retrieval.router;

import com.cudx.cloud.retrieval.enums.QueryIntent;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.model.RetrievalContext;

import java.util.List;

/**
 * 检索前查询路由与改写扩展点（Query Routing & Rewriting SPI）。
 * <p>
 * 根据原始查询的语义形态与长度特征，动态决策意图分类、子查询拆解列表、多路融合权重及精排开关，
 * 避免“一套静态参数打天下”导致的局部退化。
 */
public interface QueryRouter {

    /**
     * 查询路由与改写执行计划。
     *
     * @param intent                 识别出的查询意图
     * @param subQueries             实际用于召回的查询列表（单元素表示无需拆解，多元素表示复合多跳拆解结果）
     * @param effectiveVectorWeight  路由后生效的向量路权重
     * @param effectiveKeywordWeight 路由后生效的关键词路权重
     * @param skipRerank             是否建议跳过精排（如非 QA 长段落续写/查重）
     * @param routeReason            人类可读的路由决策说明（用于调试诊断）
     */
    record QueryRoutePlan(
            QueryIntent intent,
            List<String> subQueries,
            double effectiveVectorWeight,
            double effectiveKeywordWeight,
            boolean skipRerank,
            String routeReason
    ) {}

    /**
     * 返回路由实现唯一编码。
     *
     * @return 路由器编码
     */
    String code();

    /**
     * 对本次在线检索上下文进行意图识别、参数路由与可选子查询拆解。
     *
     * @param context 在线检索上下文
     * @return 路由与改写执行计划
     */
    QueryRoutePlan route(RetrievalContext context);

    /**
     * 返回用于能力发现接口展示的描述信息。
     *
     * @return 能力描述符
     */
    RagCapabilityDescriptor describe();
}
