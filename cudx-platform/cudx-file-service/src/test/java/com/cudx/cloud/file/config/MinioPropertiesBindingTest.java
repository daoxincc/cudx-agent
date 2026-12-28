package com.cudx.cloud.file.config;

import io.minio.MinioClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MinioProperties} 真实 {@code application.yml} 绑定与 {@link MinioConfig} 预签名回退契约测试。
 */
class MinioPropertiesBindingTest {

    private final MinioConfig minioConfig = new MinioConfig();

    @Test
    @DisplayName("真实 YAML 绑定：仅配置 MINIO_ENDPOINT 未配置 MINIO_PUBLIC_ENDPOINT 时，预签名客户端必须回退复用主客户端")
    void yamlBinding_onlyEndpointConfigured_presignClientReusesPrimaryClient() throws IOException {
        MinioProperties props = bindFromApplicationYaml(Map.of(
                "MINIO_ENDPOINT", "http://cudx-minio:9000"
        ));

        assertEquals("http://cudx-minio:9000", props.getEndpoint());
        assertTrue(props.getPublicEndpoint() == null || props.getPublicEndpoint().isBlank(),
                "未配置 MINIO_PUBLIC_ENDPOINT 时不得被硬编码 localhost 覆盖");

        MinioClient primary = minioConfig.minioClient(props);
        MinioClient presign = minioConfig.minioPresignClient(props, primary);
        assertSame(primary, presign, "未配置 publicEndpoint 时必须复用主 MinioClient");
    }

    @Test
    @DisplayName("真实 YAML 绑定：显式配置不同 MINIO_PUBLIC_ENDPOINT 时，必须创建独立预签名客户端")
    void yamlBinding_distinctPublicEndpoint_createsDedicatedPresignClient() throws IOException {
        MinioProperties props = bindFromApplicationYaml(Map.of(
                "MINIO_ENDPOINT", "http://cudx-minio:9000",
                "MINIO_PUBLIC_ENDPOINT", "https://files.example.com"
        ));

        assertEquals("https://files.example.com", props.getPublicEndpoint());

        MinioClient primary = minioConfig.minioClient(props);
        MinioClient presign = minioConfig.minioPresignClient(props, primary);
        assertNotSame(primary, presign);
    }

    @Test
    @DisplayName("真实 YAML 绑定：支持绑定 allowed-extensions 列表与上传体积上限")
    void yamlBinding_bindsAllowedExtensionsAndLimits() throws IOException {
        MinioProperties props = bindFromApplicationYaml(Map.of(
                "cudx.minio.allowed-extensions[0]", "pdf",
                "cudx.minio.allowed-extensions[1]", "png",
                "MINIO_MAX_FILE_SIZE_MB", "50"
        ));

        assertEquals(List.of("pdf", "png"), props.getAllowedExtensions());
        assertEquals(50L, props.getMaxFileSizeMb());
    }

    private MinioProperties bindFromApplicationYaml(Map<String, Object> overrides) throws IOException {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);

        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        for (PropertySource<?> source : loader.load("application.yml", new ClassPathResource("application.yml"))) {
            env.getPropertySources().addLast(source);
        }
        if (!overrides.isEmpty()) {
            env.getPropertySources().addFirst(new MapPropertySource("test-overrides", overrides));
        }
        return Binder.get(env).bindOrCreate("cudx.minio", MinioProperties.class);
    }
}
