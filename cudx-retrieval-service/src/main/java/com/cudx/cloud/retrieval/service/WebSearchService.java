package com.cudx.cloud.retrieval.service;

import com.cudx.cloud.common.dto.CitationItem;

import java.util.List;
import java.util.Map;

/**
 * 联网搜索与网页正文抓取服务接口。
 */
public interface WebSearchService {

    List<CitationItem> searchWeb(String query, int maxResults);

    Map<String, Object> fetchWebPage(String url, int maxChars);
}
