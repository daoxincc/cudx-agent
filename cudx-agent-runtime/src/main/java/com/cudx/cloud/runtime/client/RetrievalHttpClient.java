package com.cudx.cloud.runtime.client;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.dto.CitationItem;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

import java.util.List;
import java.util.Map;

/**
 * 检索微服务（{@code cudx-retrieval-service}）声明式 HTTP 接口客户端。
 */
@HttpExchange("/api/v1/search")
public interface RetrievalHttpClient {

    @PostExchange("/docs")
    R<List<CitationItem>> searchDocs(@RequestBody Map<String, Object> body);

    @PostExchange("/web")
    R<List<CitationItem>> searchWeb(@RequestBody Map<String, Object> body);

    @PostExchange("/fetch")
    R<Map<String, Object>> fetchWeb(@RequestBody Map<String, Object> body);
}
