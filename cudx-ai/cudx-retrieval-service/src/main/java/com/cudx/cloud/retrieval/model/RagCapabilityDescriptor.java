package com.cudx.cloud.retrieval.model;

import java.util.Map;

/**
 * RAG 扩展算子能力自描述对象（面向前端动态能力展示及后续统一工作流节点注册）。
 *
 * @param category    能力类别（PARSER / CHUNKER / ENRICHER / TOKENIZER / RETRIEVER / FUSION / POST_PROCESSOR）
 * @param code        算子唯一编码
 * @param displayName 面向业务用户的中文展示名称（严禁包含底层基础设施名称）
 * @param description 算子用途说明
 * @param available   当前运行环境是否可用
 * @param metadata    附加元数据（如支持的格式、默认参数等）
 */
public record RagCapabilityDescriptor(
        String category,
        String code,
        String displayName,
        String description,
        boolean available,
        Map<String, Object> metadata
) {}
