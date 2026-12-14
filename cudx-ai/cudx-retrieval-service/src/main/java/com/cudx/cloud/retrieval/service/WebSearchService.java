package com.cudx.cloud.retrieval.service;

import com.cudx.cloud.api.retrieval.dto.CitationItem;

import java.util.List;
import java.util.Map;

/**
 * 联网搜索与网页正文抓取服务接口。
 */
public interface WebSearchService {

    /**
     * 通过自托管 SearXNG 引擎执行互联网实时搜索。
     *
     * @param query      搜索关键词或自然语言问题
     * @param maxResults 期望返回的最大结果条数
     * @return 搜索结果引用条目列表
     */
    List<CitationItem> searchWeb(String query, int maxResults);

    /**
     * 抓取并清洗指定 URL 网页的正文内容（优先 Crawl4AI，不可用时自动降级为 Jsoup）。
     *
     * @param url      目标网页的完整 URL
     * @param maxChars 返回正文的最大字符截断长度
     * @return 包含网页正文、抓取引擎与原始链接的结果 Map
     */
    Map<String, Object> fetchWebPage(String url, int maxChars);
}
