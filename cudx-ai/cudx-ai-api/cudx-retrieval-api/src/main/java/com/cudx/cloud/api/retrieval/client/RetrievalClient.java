package com.cudx.cloud.api.retrieval.client;

import com.cudx.cloud.api.retrieval.dto.CitationItem;
import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

import java.util.List;
import java.util.Map;

/**
 * 知识库检索服务（{@code cudx-retrieval-service}）声明式 HTTP 接口客户端。
 */
@HttpExchange("http://cudx-retrieval-service/api/v1/search")
public interface RetrievalClient {

    /**
     * 执行企业知识库文档向量检索。
     *
     * @param body 检索请求参数（如 query、kbId、topK 等）
     * @return 包含命中引用条目列表的统一响应对象
     */
    @PostExchange("/docs")
    R<List<CitationItem>> searchDocs(@RequestBody Map<String, Object> body);

    /**
     * 执行互联网实时搜索。
     *
     * @param body 搜索请求参数（如 query、topK 等）
     * @return 包含网络搜索结果引用列表的统一响应对象
     */
    @PostExchange("/web")
    R<List<CitationItem>> searchWeb(@RequestBody Map<String, Object> body);

    /**
     * 抓取指定网页 URL 的正文内容。
     *
     * @param body 抓取请求参数（包含目标 url 等）
     * @return 包含网页标题与正文内容的统一响应对象
     */
    @PostExchange("/fetch")
    R<Map<String, Object>> fetchWeb(@RequestBody Map<String, Object> body);
}
