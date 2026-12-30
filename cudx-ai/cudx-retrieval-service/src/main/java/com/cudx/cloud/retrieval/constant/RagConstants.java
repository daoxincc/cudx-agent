package com.cudx.cloud.retrieval.constant;

import java.util.Set;

/**
 * RAG 文档解析、切片与混合检索核心常量定义。
 */
public final class RagConstants {

    /** 禁止外部实例化常量类。 */
    private RagConstants() {
    }

    /** 默认目标切片大小（字符/近似 Token 基准） */
    public static final int DEFAULT_CHUNK_SIZE = 800;
    /** 最小允许切片大小 */
    public static final int MIN_CHUNK_SIZE = 150;
    /** 默认相邻切片重叠长度 */
    public static final int DEFAULT_CHUNK_OVERLAP = 120;
    /** 父子分块最小父块大小 */
    public static final int MIN_PARENT_CHUNK_SIZE = 1200;
    /** 父子分块最大子块大小 */
    public static final int MAX_CHILD_CHUNK_SIZE = 400;
    /** 父子分块最小重叠长度 */
    public static final int MIN_PARENT_OVERLAP = 120;
    /** 父子分块最小子块重叠长度 */
    public static final int MIN_CHILD_OVERLAP = 40;
    /** Markdown 章节正文最小保留预算 */
    public static final int MIN_SECTION_BODY_LIMIT = 120;
    /** Excel 单个表格切片最大数据行数（含表头复写保护） */
    public static final int MAX_TABLE_ROWS_PER_CHUNK = 25;
    /** PDF 判定为高频页眉/页脚的最低页面出现比例 */
    public static final double PDF_HEADER_FOOTER_FREQ_THRESHOLD = 0.6;
    /** PDF 页眉/页脚候选行的最大长度 */
    public static final int PDF_HEADER_FOOTER_MAX_LINE_LEN = 80;
    /** 判定启用 PDF 页眉页脚去噪的最小总页数 */
    public static final int PDF_HEADER_FOOTER_MIN_PAGES = 3;
    /** 判定启用 PDF 奇偶页交替页眉/页脚去噪的最小总页数 */
    public static final int PDF_ALTERNATING_HEADER_MIN_PAGES = 4;
    /** PDF 奇偶页组内判定为交替页眉/页脚的最小命中页数 */
    public static final int PDF_ALTERNATING_HEADER_MIN_GROUP_HITS = 2;
    /** PDF 双栏版面判定时单侧最少独立文本段数量 */
    public static final int PDF_TWO_COLUMN_MIN_LINES_PER_SIDE = 4;
    /** PDF 双栏中轴空白沟搜索起点（相对页宽比例） */
    public static final double PDF_TWO_COLUMN_GUTTER_MIN_RATIO = 0.40;
    /** PDF 双栏中轴空白沟搜索终点（相对页宽比例） */
    public static final double PDF_TWO_COLUMN_GUTTER_MAX_RATIO = 0.60;
    /** PDF 双栏中轴最小有效空白沟宽度（相对页宽比例） */
    public static final double PDF_TWO_COLUMN_GUTTER_MIN_GAP_RATIO = 0.015;
    /** PDF 双栏版面允许的最大跨中轴通栏段比例 */
    public static final double PDF_TWO_COLUMN_MAX_SPANNING_RATIO = 0.35;

    /** 精排短词动态阈值适配的最大有效查询字符数（不含空白与标点） */
    public static final int SHORT_QUERY_MAX_EFFECTIVE_CHARS = 6;
    /** 精排短词动态阈值衰减安全下限（保障域外负样本防幻觉底线） */
    public static final double SHORT_QUERY_RERANK_THRESHOLD_FLOOR = 0.05;
    /** 触发精排短词动态阈值适配的最高配置阈值上限（超过此值视为强严格过滤，不做衰减） */
    public static final double SHORT_QUERY_RERANK_ADAPT_MAX_THRESHOLD = 0.30;
    /** 精排短词动态阈值平滑衰减系数 */
    public static final double SHORT_QUERY_RERANK_DECAY_FACTOR = 0.5;
    /** 自然语言短词查询路由后的默认语义向量权重（语义主导，防止大库词法噪声挤出正例） */
    public static final double SHORT_KEYWORD_VECTOR_WEIGHT = 0.72;
    /** 自然语言短词查询路由后的默认词法关键词权重 */
    public static final double SHORT_KEYWORD_LEXICAL_WEIGHT = 0.28;
    /** 精确编码/标识符查询路由后的默认语义向量权重（强字面精确匹配倾斜） */
    public static final double CODE_KEYWORD_VECTOR_WEIGHT = 0.55;
    /** 精确编码/标识符查询路由后的默认词法关键词权重 */
    public static final double CODE_KEYWORD_LEXICAL_WEIGHT = 0.45;
    /** 判定为非问答长文本（续写/摘要/查重）的最小字符长度 */
    public static final int NON_QA_LONG_PASSAGE_MIN_CHARS = 140;
    /** 触发复合多跳问题拆解的最小查询字符长度 */
    public static final int COMPLEX_QUERY_MIN_CHARS = 28;
    /** 复合问题自动拆解生成的最大原子子查询数量 */
    public static final int MAX_DECOMPOSED_SUB_QUERIES = 3;
    /** 轻量查询路由与改写器扩展编码 */
    public static final String ROUTER_LIGHTWEIGHT = "LIGHTWEIGHT_QUERY_ROUTER";

    /** RRF 倒数排名融合平滑常数 K（收紧平滑度以放大头部排名区分度，防止尾部双路噪声挤压冠军） */
    public static final double RRF_K = 20.0;
    /** 默认语义向量路权重 */
    public static final double DEFAULT_VECTOR_WEIGHT = 0.75;
    /** 默认多语言词法路权重 */
    public static final double DEFAULT_KEYWORD_WEIGHT = 0.25;
    /** 词法通道置信度平滑饱和基准值（kw / (kw + pivot) 映射到 [0, 1)） */
    public static final double LEXICAL_CONFIDENCE_PIVOT = 0.6;
    /** 通道未提供原始分时的默认置信度兜底值 */
    public static final double DEFAULT_CHANNEL_CONFIDENCE = 0.5;
    /** 默认相关性最低分阈值（0 表示不截断） */
    public static final double DEFAULT_MIN_SCORE_THRESHOLD = 0.0;
    /** 默认 TopK 召回条数 */
    public static final int DEFAULT_TOP_K = 5;
    /** 允许的最大 TopK 上限 */
    public static final int MAX_TOP_K = 20;
    /** 默认精排候选池大小（Rerank TopN） */
    public static final int DEFAULT_RERANK_TOP_N = 20;
    /** 允许的最大精排候选池上限（Rerank TopN） */
    public static final int MAX_RERANK_TOP_N = 50;
    /** 默认自动精排候选池倍率（与粗召回池解耦，避免盲目放大精排池增加 GPU 延迟） */
    public static final int AUTO_RERANK_POOL_MULTIPLIER = 3;
    /** 召回候选池最小条数 */
    public static final int MIN_CANDIDATE_LIMIT = 12;
    /** 单路粗召回候选池倍率（放宽单路粗召回上限以提升万级大库高难查询覆盖率，不增加精排池成本） */
    public static final int CANDIDATE_POOL_MULTIPLIER = 5;
    /** 默认邻接窗口扩展半径（0 表示关闭，1 表示前后各扩展 1 个相邻切片） */
    public static final int DEFAULT_ADJACENT_WINDOW = 0;
    /** 邻接窗口最大扩展半径 */
    public static final int MAX_ADJACENT_WINDOW = 2;
    /** 摘要片段截断最大字符数 */
    public static final int SNIPPET_MAX_CHARS = 360;
    /** 词法查询最多保留的查询词数量（防超长问句构造过大 tsquery） */
    public static final int MAX_LEXICAL_QUERY_TERMS = 24;
    /** 文本向量化单批大小 */
    public static final int EMBEDDING_BATCH_SIZE = 16;
    /** 单段切片送入向量模型的最大字符截断长度 */
    public static final int EMBEDDING_MAX_INPUT_CHARS = 4000;
    /** 单条检索查询送入向量模型的最大字符截断长度 */
    public static final int EMBEDDING_QUERY_MAX_CHARS = 2000;
    /** 精排服务本地配置缓存过期时间（毫秒） */
    public static final long MODEL_CONFIG_CACHE_TTL_MS = 60_000L;
    /** 精排/向量服务解析失败后的短暂负缓存时间（毫秒） */
    public static final long MODEL_CONFIG_FAIL_CACHE_TTL_MS = 15_000L;
    /** 已建立数据库 HNSW 局部表达式索引的标准向量维度集合 */
    public static final Set<Integer> INDEXED_VECTOR_DIMENSIONS = Set.of(768, 1024, 1536);

    /** 默认召回器通道标识：向量语义召回 */
    public static final String CHANNEL_VECTOR = "VECTOR";
    /** 默认召回器通道标识：多语言词法召回 */
    public static final String CHANNEL_LEXICAL = "LEXICAL";
    /** 默认解析器扩展点编码：本地结构化解析 */
    public static final String PARSER_LOCAL_STRUCTURED = "LOCAL_STRUCTURED";
    /** 多模态视觉 PDF 解析器扩展点编码 */
    public static final String PARSER_VISION_PDF = "VISION_PDF";
    /** PDF 视觉解析页面渲染默认 DPI（兼顾图表文字清晰度与传输体积） */
    public static final float PDF_VISION_RENDER_DPI = 150f;
    /** 单份 PDF 触发多模态视觉解析的默认最大页数上限（防超大文档失控消耗 Token） */
    public static final int PDF_VISION_MAX_PAGES_DEFAULT = 30;
    /** 视觉大模型单页解析最大输出 Token 数（兼容思考型多模态模型的思维链与密集表格/图文页完整输出） */
    public static final int PDF_VISION_MAX_TOKENS = 16384;
    /** 视觉大模型单页解析 HTTP 建连超时（秒） */
    public static final int PDF_VISION_CONNECT_TIMEOUT_SECONDS = 15;
    /** 视觉大模型单页解析 HTTP 读取超时（秒，兼容思考型多模态模型长页解析耗时） */
    public static final int PDF_VISION_READ_TIMEOUT_SECONDS = 180;
    /** 视觉大模型单页输出触发长度截断时的最大自动续写次数 */
    public static final int PDF_VISION_MAX_CONTINUATIONS = 2;
    /** 默认分词器编码：Unicode ICU 多语言分词 */
    public static final String TOKENIZER_ICU_MULTILINGUAL = "ICU_MULTILINGUAL";
    /** 默认融合策略编码：加权 RRF */
    public static final String FUSION_WEIGHTED_RRF = "WEIGHTED_RRF";
    /** 默认精排扩展编码：动态模型精排 */
    public static final String RERANK_DYNAMIC = "DYNAMIC_MODEL_RERANK";
    /** 文档级多样性重排后处理器编码 */
    public static final String POST_PROCESSOR_DOC_DIVERSITY = "DOC_DIVERSITY";
    /** 多样性重排第一轮单文档主切片默认配额 */
    public static final int DIVERSITY_PRIMARY_PER_DOC = 1;
    /** 单文档主切片配额允许的最大配置上限（0 表示不限制） */
    public static final int MAX_CHUNKS_PER_DOC_CAP = 10;
    /** 触发多样性重排处理的最小候选池大小 */
    public static final int DIVERSITY_MIN_CANDIDATES = 2;
}
