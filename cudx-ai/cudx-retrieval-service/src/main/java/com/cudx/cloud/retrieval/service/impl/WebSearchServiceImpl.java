package com.cudx.cloud.retrieval.service.impl;

import com.cudx.cloud.api.retrieval.dto.CitationItem;
import com.cudx.cloud.api.retrieval.enums.CitationSourceType;
import com.cudx.cloud.common.security.SafeOutboundHttpClient;
import com.cudx.cloud.common.security.UrlSafetyValidator;
import com.cudx.cloud.retrieval.service.WebSearchService;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 私有化联网检索与网页正文抓取服务。
 * <p>
 * 两阶段流水线设计：
 * <ol>
 *     <li><b>发现层</b>：调用自托管 SearXNG（{@code /search?format=json}）聚合搜索引擎结果；</li>
 *     <li><b>抓取清洗层</b>：优先调用私有化 Crawl4AI 提取 LLM-ready Markdown，若未部署或不可达则自动降级为纯 Java Jsoup 抓取清洗。</li>
 * </ol>
 */
@Slf4j
@Service
public class WebSearchServiceImpl implements WebSearchService {

    private static final int FETCH_TIMEOUT_MS = 10_000;
    private static final int FETCH_MAX_RESPONSE_BYTES = 2 * 1024 * 1024;

    private final RestClient restClient;
    private final SafeOutboundHttpClient safeOutboundHttpClient;
    private final String searxngBaseUrl;
    private final String crawl4aiBaseUrl;

    /**
     * 构造私有化联网检索与网页正文抓取服务。
     *
     * @param searxngBaseUrl  自托管 SearXNG 服务基础地址
     * @param crawl4aiBaseUrl 自托管 Crawl4AI 服务基础地址
     */
    public WebSearchServiceImpl(
            @Value("${cudx.retrieval.searxng-base-url:http://localhost:8088}") String searxngBaseUrl,
            @Value("${cudx.retrieval.crawl4ai-base-url:http://localhost:11235}") String crawl4aiBaseUrl) {
        this.restClient = RestClient.create();
        this.safeOutboundHttpClient = new SafeOutboundHttpClient();
        this.searxngBaseUrl = trimSlash(searxngBaseUrl);
        this.crawl4aiBaseUrl = trimSlash(crawl4aiBaseUrl);
    }

    /**
     * 调用自托管 SearXNG 执行实时联网搜索。
     *
     * @param query      搜索关键词
     * @param maxResults 最大返回条数（1~10）
     * @return 结构化网页引用列表
     */
    @SuppressWarnings("unchecked")
    public List<CitationItem> searchWeb(String query, int maxResults) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        int limit = Math.max(1, Math.min(maxResults, 10));
        URI uri = UriComponentsBuilder.fromUriString(searxngBaseUrl + "/search")
                .queryParam("q", query)
                .queryParam("format", "json")
                .queryParam("language", "zh-CN")
                .build()
                .encode()
                .toUri();
        try {
            Map<String, Object> resp = restClient.get()
                    .uri(uri)
                    .retrieve()
                    .body(Map.class);
            List<CitationItem> items = new ArrayList<>();
            if (resp != null && resp.get("results") instanceof List<?> results) {
                int idx = 0;
                for (Object obj : results) {
                    if (idx >= limit) break;
                    if (obj instanceof Map<?, ?> r) {
                        String title = String.valueOf(r.get("title") != null ? r.get("title") : "未命名网页");
                        String url = String.valueOf(r.get("url") != null ? r.get("url") : "");
                        String content = String.valueOf(r.get("content") != null ? r.get("content") : "");
                        double score = r.get("score") instanceof Number n ? n.doubleValue() : 0.0;
                        if (!url.isBlank()) {
                            idx++;
                            items.add(new CitationItem("web-" + idx, CitationSourceType.WEB, title, url, content, score));
                        }
                    }
                }
            }
            return items;
        } catch (Exception ex) {
            log.warn("Web search engine failed at {}: {}", searxngBaseUrl, ex.getMessage());
            throw new IllegalStateException("联网检索服务暂时不可用，请稍后重试", ex);
        }
    }

    /**
     * 抓取指定网页正文并清洗为高密度纯文本 / Markdown。
     * 入口执行严格 SSRF 校验，禁止访问内网、回环与云元数据地址。
     *
     * @param url      目标网页 URL
     * @param maxChars 最大截断字符数（默认 4000）
     * @return 清洗后的网页正文与使用引擎标识
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> fetchWebPage(String url, int maxChars) {
        String safeUrl = UrlSafetyValidator.validateExternalUrl(url).toString();
        int limit = Math.max(500, Math.min(maxChars, 12000));
        // 1. 优先尝试无头浏览器抓取
        try {
            Map<String, Object> resp = restClient.post()
                    .uri(crawl4aiBaseUrl + "/crawl")
                    .body(Map.of("urls", List.of(safeUrl), "priority", 8))
                    .retrieve()
                    .body(Map.class);
            if (resp != null && resp.get("results") instanceof List<?> results && !results.isEmpty()
                    && results.getFirst() instanceof Map<?, ?> first) {
                Object md = first.get("markdown");
                String text = md instanceof String s ? s : (md instanceof Map<?, ?> m ? String.valueOf(m.get("fit_markdown")) : "");
                if (text != null && !text.isBlank()) {
                    return Map.of(
                            "url", safeUrl,
                            "engine", "headless",
                            "content", text.length() > limit ? text.substring(0, limit) + "..." : text
                    );
                }
            }
        } catch (Exception ex) {
            log.debug("Headless crawler unavailable ({}), falling back to HTML parser for {}", ex.getMessage(), safeUrl);
        }

        // 2. 纯 Java 安全出站抓取 + Jsoup 离线解析（单次 DNS 校验并绑定连接 IP，禁重定向防 302 穿透内网）
        try {
            SafeOutboundHttpClient.OutboundRequest outboundReq = new SafeOutboundHttpClient.OutboundRequest(
                    safeUrl,
                    "GET",
                    Map.of("User-Agent", "Mozilla/5.0 (compatible; cudx-agent/1.0)"),
                    null,
                    FETCH_TIMEOUT_MS,
                    true,
                    FETCH_MAX_RESPONSE_BYTES
            );
            SafeOutboundHttpClient.OutboundResponse resp = safeOutboundHttpClient.execute(outboundReq);
            if (resp.statusCode() >= 300 && resp.statusCode() < 400) {
                throw new IllegalStateException("目标网页返回重定向（HTTP " + resp.statusCode() + "），已安全拒绝跟随");
            }
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new IllegalStateException("目标网页返回异常状态码 HTTP " + resp.statusCode());
            }
            Document doc = Jsoup.parse(resp.body(), safeUrl);
            doc.select("script, style, nav, footer, header, aside, noscript").remove();
            String title = doc.title();
            String bodyText = doc.body() != null ? doc.body().text() : doc.text();
            String trimmed = bodyText.length() > limit ? bodyText.substring(0, limit) + "..." : bodyText;
            return Map.of(
                    "url", safeUrl,
                    "title", title,
                    "engine", "standard",
                    "content", trimmed
            );
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("网页抓取已中断", ex);
        } catch (Exception ex) {
            throw new IllegalStateException("网页抓取失败: " + ex.getMessage(), ex);
        }
    }

    /**
     * 去除 URL 末尾多余的斜杠字符。
     *
     * @param url 原始 URL
     * @return 去除尾部斜杠后的 URL
     */
    private String trimSlash(String url) {
        return url != null && url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
