package com.cudx.cloud.retrieval.postprocessor;

import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.model.RetrievalContext;
import com.cudx.cloud.retrieval.model.ScoredChunk;

import java.util.List;

/**
 * 检索候选后处理器 SPI 扩展接口。
 * <p>
 * 按 {@link #order()} 升序链式执行，典型职责包括父块回溯去重、相关性阈值过滤、邻接切片窗口扩展等。
 */
public interface RetrievalPostProcessor {

    /**
     * 后处理器在在线检索管线中的执行阶段枚举。
     */
    enum Stage {
        /** 融合之后、精排之前执行（如父子去重，避免冗余候选占用精排配额）。 */
        PRE_RERANK,
        /** 精排之后、输出之前执行（如相关性阈值截断、邻接窗口上下文扩展）。 */
        POST_RERANK
    }

    /**
     * 返回后处理器唯一编码。
     *
     * @return 后处理器编码
     */
    String code();

    /**
     * 返回后处理链执行顺序（数值越小越先执行）。
     *
     * @return 执行顺序号
     */
    default int order() {
        return 100;
    }

    /**
     * 返回后处理器所属执行阶段（默认在精排后执行）。
     *
     * @return 执行阶段
     */
    default Stage stage() {
        return Stage.POST_RERANK;
    }

    /**
     * 对候选切片列表执行后处理。
     *
     * @param candidates 上游候选切片列表
     * @param context    在线检索上下文
     * @return 后处理后的候选切片列表
     */
    List<ScoredChunk> process(List<ScoredChunk> candidates, RetrievalContext context);

    /**
     * 返回当前后处理器的能力自描述信息。
     *
     * @return 能力自描述对象
     */
    RagCapabilityDescriptor describe();
}
