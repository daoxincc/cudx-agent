package com.cudx.cloud.retrieval.tokenizer;

import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;

import java.util.List;

/**
 * 多语言文本分词与词法查询构造 SPI 接口。
 * <p>
 * 屏蔽底层分词实现差异（默认基于 Unicode ICU 多语言混排分词），为入库全文索引与检索查询提供一致的词元化结果。
 */
public interface TextTokenizer {

    /**
     * 返回分词器唯一编码。
     *
     * @return 分词器编码
     */
    String code();

    /**
     * 将多语言混排文本切分为标准化词元列表。
     *
     * @param text 待分词文本
     * @return 规范化后的词元列表
     */
    List<String> tokenize(String text);

    /**
     * 生成适用于数据库 {@code to_tsvector('simple', ...)} 建索的空格分隔词元串。
     *
     * @param text 待建索文本
     * @return 空格分隔的标准化词元串
     */
    String toTsVectorInput(String text);

    /**
     * 将用户查询语句构造为容错的 {@code to_tsquery('simple', ...)} 逻辑表达式（支持多语言 OR 召回防过严漏召）。
     *
     * @param query 用户检索问句
     * @return 合法的 tsquery 表达式字符串；无有效词元时返回空字符串
     */
    String toTsQueryExpression(String query);

    /**
     * 估算中英文混排文本的近似 Token 数量。
     *
     * @param text 待估算文本
     * @return 近似 Token 数量
     */
    int estimateTokens(String text);

    /**
     * 返回当前分词器的能力自描述信息。
     *
     * @return 能力自描述对象
     */
    RagCapabilityDescriptor describe();
}
