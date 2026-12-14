package com.cudx.cloud.retrieval;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;

/**
 * 私有化检索微服务启动类。
 * <p>
 * 负责本地文档解析切片、PostgreSQL {@code pgvector + tsvector + pg_trgm} Hybrid RAG 混合检索，
 * 以及自托管 SearXNG + Crawl4AI（含纯 Java Jsoup 降级）联网搜索。
 */
@SpringBootApplication
@EnableDiscoveryClient
@MapperScan("com.cudx.cloud.retrieval.**.mapper")
public class CudxRetrievalApplication {

    /**
     * 微服务主入口方法。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        SpringApplication.run(CudxRetrievalApplication.class, args);
    }
}
