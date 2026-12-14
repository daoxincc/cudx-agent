package com.cudx.cloud.file.config;

import io.minio.MinioClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * MinIO 客户端自动装配配置：
 * 区分服务端直连客户端与面向浏览器签发预签名 URL 的客户端，
 * 避免容器内网域名与外部访问域名不一致导致 AWS Signature V4 签名失效。
 */
@Configuration
@EnableConfigurationProperties(MinioProperties.class)
public class MinioConfig {

    /**
     * 构造服务端内部访问使用的主 {@link MinioClient}。
     *
     * @param properties MinIO 配置属性
     * @return 主 MinIO 客户端实例
     */
    @Bean("minioClient")
    @Primary
    public MinioClient minioClient(MinioProperties properties) {
        return MinioClient.builder()
                .endpoint(properties.getEndpoint())
                .credentials(properties.getAccessKey(), properties.getSecretKey())
                .build();
    }

    /**
     * 构造用于生成浏览器可访问预签名 URL 的 {@link MinioClient}。
     * 若 {@code publicEndpoint} 与 {@code endpoint} 相同，则直接复用主客户端。
     *
     * @param properties  MinIO 配置属性
     * @param minioClient 主 MinIO 客户端
     * @return 预签名专用 MinIO 客户端
     */
    @Bean("minioPresignClient")
    public MinioClient minioPresignClient(MinioProperties properties, MinioClient minioClient) {
        String publicEndpoint = properties.getPublicEndpoint();
        if (publicEndpoint == null || publicEndpoint.isBlank()
                || publicEndpoint.trim().equals(properties.getEndpoint().trim())) {
            return minioClient;
        }
        return MinioClient.builder()
                .endpoint(publicEndpoint.trim())
                .credentials(properties.getAccessKey(), properties.getSecretKey())
                .build();
    }
}
