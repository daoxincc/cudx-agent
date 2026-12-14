package com.cudx.cloud.file.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * MinIO 对象存储连接与安全策略配置属性。
 */
@Data
@ConfigurationProperties(prefix = "cudx.minio")
public class MinioProperties {

    /**
     * 服务端内网访问地址（如 {@code http://localhost:9000} 或 {@code http://cudx-minio:9000}）。
     */
    private String endpoint = "http://localhost:9000";

    /**
     * 面向浏览器签发预签名 URL 的外部访问地址；未配置时默认与 {@link #endpoint} 一致。
     */
    private String publicEndpoint = "http://localhost:9000";

    /**
     * MinIO 访问账号（Access Key）。
     */
    private String accessKey = "cudxadmin";

    /**
     * MinIO 访问密钥（Secret Key）。
     */
    private String secretKey = "cudx123456";

    /**
     * 默认存储桶名称。
     */
    private String defaultBucket = "cudx-files";

    /**
     * 预签名 URL 默认有效时长（秒），默认 15 分钟。
     */
    private int presignExpirySeconds = 900;

    /**
     * 启动或首次上传时若桶不存在是否自动创建。
     */
    private boolean autoCreateBucket = true;

    /**
     * 单文件允许上传的最大体积（单位：MB），默认 100MB。
     */
    private long maxFileSizeMb = 100L;

    /**
     * 允许上传的文件扩展名白名单（不含点号、大小写不敏感）；为空表示不限制后缀。
     */
    private List<String> allowedExtensions = List.of();
}
