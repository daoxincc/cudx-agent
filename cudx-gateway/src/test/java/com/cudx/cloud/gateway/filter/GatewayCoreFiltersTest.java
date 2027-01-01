package com.cudx.cloud.gateway.filter;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.cudx.cloud.common.logging.CudxTraceIdConverter;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 网关基础全局过滤器（{@link ClientIpGlobalFilter}、{@link SkyWalkingTraceIdGlobalFilter}、
 * {@link AccessLogGlobalFilter}）单元测试。
 */
class GatewayCoreFiltersTest {

    @Test
    void clientIpFilter_resolvesForwardedRealIpAndNormalizesIpv6Loopback() {
        ClientIpGlobalFilter filter = new ClientIpGlobalFilter();
        assertEquals(Ordered.HIGHEST_PRECEDENCE + 1, filter.getOrder());

        // X-Forwarded-For 首跳
        AtomicReference<ServerWebExchange> captured = new AtomicReference<>();
        GatewayFilterChain chain = ex -> {
            captured.set(ex);
            return Mono.empty();
        };
        MockServerWebExchange ex1 = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/test").header("X-Forwarded-For", "192.168.1.10, 10.0.0.1").build());
        filter.filter(ex1, chain).block();
        assertEquals("192.168.1.10", captured.get().getAttribute(ClientIpGlobalFilter.ATTR_CLIENT_IP));
        assertEquals("192.168.1.10", captured.get().getRequest().getHeaders().getFirst("X-Real-IP"));

        // X-Real-IP IPv6 回环规范化
        MockServerWebExchange ex2 = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/test").header("X-Real-IP", "::1").build());
        filter.filter(ex2, chain).block();
        assertEquals("127.0.0.1", captured.get().getAttribute(ClientIpGlobalFilter.ATTR_CLIENT_IP));

        // 兜底对端地址
        MockServerWebExchange ex3 = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/test").remoteAddress(new InetSocketAddress("127.0.0.1", 55555)).build());
        filter.filter(ex3, chain).block();
        assertEquals("127.0.0.1", captured.get().getAttribute(ClientIpGlobalFilter.ATTR_CLIENT_IP));
    }

    @Test
    void traceIdFilter_reusesInboundHeaderOrGeneratesSnowflakeId() {
        SkyWalkingTraceIdGlobalFilter filter = new SkyWalkingTraceIdGlobalFilter();
        assertEquals(Ordered.HIGHEST_PRECEDENCE, filter.getOrder());

        GatewayFilterChain chain = ex -> Mono.empty();

        // 复用合法入站 X-Trace-Id
        MockServerWebExchange ex1 = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/test").header("X-Trace-Id", "inbound-trace-99").build());
        filter.filter(ex1, chain).block();
        assertEquals("inbound-trace-99", ex1.getAttribute(SkyWalkingTraceIdGlobalFilter.ATTR_TRACE_ID));
        assertEquals("inbound-trace-99", ex1.getResponse().getHeaders().getFirst("X-Trace-Id"));

        // N/A 占位符时自动生成新 TraceId
        MockServerWebExchange ex2 = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/test").header("X-Trace-Id", "N/A").build());
        filter.filter(ex2, chain).block();
        String generated = ex2.getAttribute(SkyWalkingTraceIdGlobalFilter.ATTR_TRACE_ID);
        assertNotNull(generated);
        assertEquals(generated, ex2.getResponse().getHeaders().getFirst("X-Trace-Id"));
    }

    @Test
    void accessLogFilter_logsNormalErrorStatusAndSanitizesSensitiveQueryParams() {
        Logger logger = (Logger) LoggerFactory.getLogger(AccessLogGlobalFilter.class);
        Level previous = logger.getLevel();
        String traceKey = CudxTraceIdConverter.MDC_TRACE_ID_KEY;
        String previousTrace = MDC.get(traceKey);
        var logs = new ListAppender<ILoggingEvent>() {
            /**
             * 记录日志写入时的上下文，避免断言阶段才读取线程变量。
             *
             * @param event 日志事件
             */
            @Override
            protected void append(ILoggingEvent event) {
                event.prepareForDeferredProcessing();
                super.append(event);
            }
        };
        logs.start();
        logger.addAppender(logs);
        try {
            MDC.put(traceKey, "outer");
            logger.setLevel(Level.DEBUG);
            AccessLogGlobalFilter filter = new AccessLogGlobalFilter();

            // 200 正常请求 + 敏感参数脱敏
            MockServerWebExchange okEx = MockServerWebExchange.from(
                    MockServerHttpRequest.get("/api/v1/users?token=sample-one&page=1&refresh_token=sample-two"
                                + "&accessToken=sample-three&client_secret=sample-four").build());
            okEx.getAttributes().put(SkyWalkingTraceIdGlobalFilter.ATTR_TRACE_ID, "trace-1");
            okEx.getResponse().setStatusCode(HttpStatus.OK);
            filter.filter(okEx, ex -> Mono.empty()).block();

            // 请求日志使用自己的链路标识，写完后还原外层上下文。
            assertEquals("outer", MDC.get(traceKey));
            assertEquals("trace-1", logs.list.getFirst().getMDCPropertyMap().get(traceKey));
            MockServerWebExchange warnEx = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/bad").build());
            warnEx.getResponse().setStatusCode(HttpStatus.BAD_REQUEST);
            filter.filter(warnEx, ex -> Mono.empty()).block();

            assertEquals("outer", MDC.get(traceKey));
            MDC.remove(traceKey);
            MockServerWebExchange errStatusEx = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/err").build());
            errStatusEx.getResponse().setStatusCode(HttpStatus.INTERNAL_SERVER_ERROR);
            filter.filter(errStatusEx, ex -> Mono.empty()).block();

            // OPTIONS 噪音请求
            MockServerWebExchange optionsEx = MockServerWebExchange.from(MockServerHttpRequest.options("/api/v1/users").build());
            optionsEx.getResponse().setStatusCode(HttpStatus.OK);
            filter.filter(optionsEx, ex -> Mono.empty()).block();

            // 下游链路抛异常
            MockServerWebExchange failEx = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/crash").build());
            failEx.getAttributes().put(SkyWalkingTraceIdGlobalFilter.ATTR_TRACE_ID, "trace-failure");
            var failure = new IllegalStateException("downstream error?token=sample-five");
            assertSame(failure, assertThrows(IllegalStateException.class,
                    () -> filter.filter(failEx, ex -> Mono.error(failure)).block()));

            assertNull(MDC.get(traceKey));
            assertEquals(5, logs.list.size());
            assertEquals("trace-failure", logs.list.getLast().getMDCPropertyMap().get(traceKey));
            assertEquals(List.of(Level.INFO, Level.WARN, Level.ERROR, Level.DEBUG, Level.ERROR),
                    logs.list.stream().map(ILoggingEvent::getLevel).toList());
            String message = logs.list.getFirst().getFormattedMessage();
            assertTrue(message.contains("page=1"));
            for (String key : List.of("token", "refresh_token", "accessToken", "client_secret")) {
                assertTrue(message.contains(key + "=***"), key);
            }
            for (var event : logs.list) {
                assertFalse(event.getFormattedMessage().contains("sample-"));
                assertNull(event.getThrowableProxy(), "访问日志不应附带可能包含原始请求的异常");
            }
        } finally {
            if (previousTrace == null) {
                MDC.remove(traceKey);
            } else {
                MDC.put(traceKey, previousTrace);
            }
            logger.detachAppender(logs);
            logs.stop();
            logger.setLevel(previous);
        }
    }
}
