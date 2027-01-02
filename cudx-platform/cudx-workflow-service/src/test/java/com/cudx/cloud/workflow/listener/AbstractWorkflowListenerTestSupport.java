package com.cudx.cloud.workflow.listener;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.api.integration.client.IntegrationClient;
import com.cudx.cloud.workflow.entity.WfListenerLogEntity;
import com.cudx.cloud.workflow.mapper.WfListenerLogMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * {@link WorkflowListenerDispatcher} 系列单元测试公共基类。
 * <p>
 * 负责初始化 MyBatis-Plus Lambda 表元信息、本地回环 Mock {@link HttpServer}
 * 以及公共 Mockito 依赖与回环 {@link RestClient.Builder}。
 */
@ExtendWith(MockitoExtension.class)
abstract class AbstractWorkflowListenerTestSupport {

    protected static HttpServer server;
    protected static int serverPort;

    @Mock
    protected DiscoveryClient discoveryClient;
    @Mock
    protected IntegrationClient integrationClient;
    @Mock
    protected WfListenerLogMapper logMapper;
    @Mock
    protected WorkflowListenerLogService logService;

    protected final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeAll
    static void initAll() throws IOException {
        MybatisConfiguration config = new MybatisConfiguration();
        config.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), WfListenerLogEntity.class);

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/workflow-listener/handlers", ex -> writeJson(ex, 200,
                "{\"code\":0,\"data\":[{\"code\":\"orderCheck\",\"name\":\"订单校验\",\"description\":\"d\"}]}"));
        server.createContext("/api/v1/workflow-listener/invoke", ex -> {
            String q = ex.getRequestURI().getQuery();
            if (q != null && q.contains("blockHandler")) {
                writeJson(ex, 200, "{\"code\":0,\"data\":{\"success\":false,\"message\":\"预算不足\"}}");
            } else if (q != null && q.contains("errCodeHandler")) {
                writeJson(ex, 200, "{\"code\":500,\"message\":\"内部异常\"}");
            } else {
                writeJson(ex, 200, "{\"code\":0,\"data\":{\"success\":true,\"message\":\"ok\",\"variables\":{\"approvedLevel\":2}}}");
            }
        });
        server.createContext("/api/v1/system/internal/participants/resolve", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (body.contains("trigger-error")) {
                writeJson(ex, 500, "{\"code\":500,\"message\":\"boom\"}");
            } else {
                writeJson(ex, 200, "{\"code\":0,\"data\":[{\"id\":\"u1\",\"displayName\":\"张三\"},{\"id\":\"u2\",\"username\":\"lisi\"}]}");
            }
        });
        server.start();
        serverPort = server.getAddress().getPort();
    }

    @AfterAll
    static void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    /**
     * 向本地 Mock HTTP 响应写入指定状态码的 JSON 文本。
     *
     * @param ex     HTTP 交换上下文
     * @param status HTTP 状态码
     * @param json   响应 JSON 文本
     * @throws IOException 写入响应流失败时抛出
     */
    protected static void writeJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    /**
     * 将所有逻辑服务名 URL 重定向到本地回环 Mock HttpServer 的 RestClient.Builder。
     *
     * @return 回环 RestClient 构建器
     */
    protected RestClient.Builder loopbackBuilder() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory() {
            @Override
            public ClientHttpRequest createRequest(URI uri, HttpMethod httpMethod) throws IOException {
                String pathAndQuery = uri.getRawPath() + (uri.getRawQuery() != null ? "?" + uri.getRawQuery() : "");
                URI local = URI.create("http://127.0.0.1:" + serverPort + pathAndQuery);
                return super.createRequest(local, httpMethod);
            }
        };
        return RestClient.builder().requestFactory(factory);
    }
}
