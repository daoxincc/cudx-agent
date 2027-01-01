package com.cudx.cloud.auth.security;

import com.cudx.cloud.auth.config.AuthorizationServerConfig;
import com.cudx.cloud.auth.controller.AuthFacadeController;
import com.cudx.cloud.common.web.CommonWebAutoConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.awaitility.Awaitility.await;

/** 只监听本机随机端口的独立续签测试进程。 */
final class RefreshHttpNode implements AutoCloseable {
    private final Process process;
    private final Path port;
    private final Path log;

    /**
     * 启动独立服务进程。
     *
     * @param directory 临时目录
     * @param user 测试用户编号
     * @param side 当前节点
     * @param peer 对端节点
     * @throws IOException 启动失败
     */
    RefreshHttpNode(Path directory, String user, String side, String peer) throws IOException {
        port = directory.resolve(side + ".port");
        log = directory.resolve(side + ".log");
        process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), RefreshHttpNode.class.getName(),
                System.getProperty("cudx.redis.test.port"), user, side, peer, port.toString())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
    }

    /**
     * 等待服务启动并返回实际监听地址。
     *
     * @return 续签地址
     * @throws IOException 读取端口失败
     */
    URI endpoint() throws IOException {
        await().atMost(Duration.ofSeconds(60)).until(() -> !process.isAlive() || Files.exists(port));
        if (!process.isAlive()) {
            throw new AssertionError(Files.readString(log));
        }
        return URI.create("http://127.0.0.1:" + Files.readString(port) + "/api/v1/auth/refresh");
    }

    /** 关闭输入流通知子进程退出，避免留下测试监听端口。 */
    @Override
    public void close() throws IOException, InterruptedException {
        try {
            process.getOutputStream().close();
            process.waitFor(10, TimeUnit.SECONDS);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
            }
        }
    }

    /** 装配生产控制器、统一前缀、异常处理及认证门面所用的安全链。 */
    @TestConfiguration(proxyBeanMethods = false)
    @EnableWebSecurity
    @Import(AuthFacadeController.class)
    @ImportAutoConfiguration({TomcatServletWebServerAutoConfiguration.class, DispatcherServletAutoConfiguration.class,
            WebMvcAutoConfiguration.class, JacksonAutoConfiguration.class, CommonWebAutoConfiguration.class})
    static class Web {
        /**
         * 加载生产默认链。
         *
         * @param http 安全配置
         * @return 默认过滤链
         * @throws Exception 配置失败
         */
        @Bean
        SecurityFilterChain security(HttpSecurity http) throws Exception {
            return new AuthorizationServerConfig().defaultSecurityFilterChain(http);
        }
    }

    /**
     * 子进程装配独立客户端，在读取原授权后等待对端。
     *
     * @param args 存储端口、用户编号、当前节点、对端节点与端口文件
     * @throws IOException 文件或输入流异常
     */
    public static void main(String[] args) throws IOException {
        var factory = new LettuceConnectionFactory("127.0.0.1", Integer.parseInt(args[0]));
        factory.afterPropertiesSet();
        try {
            var template = new StringRedisTemplate(factory);
            var facade = AuthSharedStorageTest.createFacade(template, args[1], args[2],
                    () -> AuthSharedStorageTest.awaitPeer(template, args[1], args[2], args[3]));
            try (var context = new SpringApplicationBuilder(Web.class)
                    .initializers(ctx -> ctx.getBeanFactory().registerSingleton("authFacadeService", facade))
                    .run("--spring.config.name=auth-http-test", "--spring.cloud.nacos.config.enabled=false",
                            "--spring.cloud.nacos.discovery.enabled=false", "--server.address=127.0.0.1", "--server.port=0")) {
                int actualPort = ((WebServerApplicationContext) context).getWebServer().getPort();
                // 完整写入后再发布端口，避免父进程读到空文件。
                Path pending = Path.of(args[4] + ".tmp");
                Files.writeString(pending, Integer.toString(actualPort));
                Files.move(pending, Path.of(args[4]));
                System.in.read();
            }
        } finally {
            factory.destroy();
        }
    }
}
