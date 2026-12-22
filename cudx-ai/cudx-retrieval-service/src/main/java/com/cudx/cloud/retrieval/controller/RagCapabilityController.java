package com.cudx.cloud.retrieval.controller;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.pipeline.RagCapabilityRegistry;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * RAG 扩展算子能力自描述 REST 控制器。
 */
@Tag(name = "RAG 能力清单", description = "查询检索服务已注册的文档解析、切块、召回与精排算子能力")
@RestController
@RequestMapping("/rag")
public class RagCapabilityController {

    private final RagCapabilityRegistry capabilityRegistry;

    /**
     * 构造 RAG 能力清单控制器。
     *
     * @param capabilityRegistry RAG 算子能力注册表
     */
    public RagCapabilityController(RagCapabilityRegistry capabilityRegistry) {
        this.capabilityRegistry = capabilityRegistry;
    }

    /** 查询当前检索服务已注册的 RAG 扩展算子能力清单 */
    @Operation(summary = "查询知识库解析与检索能力清单")
    @GetMapping("/capabilities")
    public R<Map<String, List<RagCapabilityDescriptor>>> listRagCapabilities() {
        return R.ok(capabilityRegistry.listCapabilities());
    }
}
