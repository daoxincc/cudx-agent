package com.cudx.cloud.integration.engine;

import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.integration.config.IntegrationSecurityProperties;
import com.cudx.cloud.integration.entity.IntEndpointEntity;
import com.cudx.cloud.integration.entity.IntSystemEntity;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SOAP 1.1 / SOAP 1.2 WebService 协议适配器单元测试。
 */
class SoapProtocolAdapterTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private SoapProtocolAdapter adapter;
    private HttpServer mockServer;
    private String baseUrl;

    @BeforeEach
    void setUp() throws Exception {
        IntegrationSecurityProperties props = new IntegrationSecurityProperties();
        props.setStrictExternalOnly(false);
        props.setMaxTimeoutMs(10_000);
        adapter = new SoapProtocolAdapter(objectMapper, props);

        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.createContext("/ws/soap11", exchange -> {
            String xml = """
                    <soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/">
                      <soapenv:Body>
                        <GetOrderResponse>
                          <OrderNo>SO-2026</OrderNo>
                          <Status>PAID</Status>
                        </GetOrderResponse>
                      </soapenv:Body>
                    </soapenv:Envelope>
                    """;
            writeResponse(exchange, 200, "text/xml; charset=UTF-8", xml);
        });
        mockServer.createContext("/ws/soap12", exchange -> {
            String xml = """
                    <env:Envelope xmlns:env="http://www.w3.org/2003/05/soap-envelope">
                      <env:Body>
                        <QueryResult>
                          <Customer><Name>ACME</Name></Customer>
                        </QueryResult>
                      </env:Body>
                    </env:Envelope>
                    """;
            writeResponse(exchange, 200, "application/soap+xml; charset=UTF-8", xml);
        });
        mockServer.createContext("/ws/fault200", exchange -> {
            String xml = """
                    <soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/">
                      <soapenv:Body>
                        <soapenv:Fault>
                          <faultcode>soapenv:Client</faultcode>
                          <faultstring>Invalid order id</faultstring>
                        </soapenv:Fault>
                      </soapenv:Body>
                    </soapenv:Envelope>
                    """;
            writeResponse(exchange, 200, "text/xml; charset=UTF-8", xml);
        });
        mockServer.createContext("/ws/fault500", exchange -> {
            String xml = """
                    <env:Envelope xmlns:env="http://www.w3.org/2003/05/soap-envelope">
                      <env:Body>
                        <env:Fault>
                          <env:Reason><env:Text>Backend unavailable</env:Text></env:Reason>
                        </env:Fault>
                      </env:Body>
                    </env:Envelope>
                    """;
            writeResponse(exchange, 500, "application/soap+xml; charset=UTF-8", xml);
        });
        mockServer.createContext("/ws/xxe", exchange -> {
            String xml = "<!DOCTYPE foo [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]><root>&xxe;</root>";
            writeResponse(exchange, 200, "text/xml; charset=UTF-8", xml);
        });
        mockServer.createContext("/ws/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", "http://127.0.0.1/other");
            writeResponse(exchange, 302, "text/plain", "redirect");
        });
        mockServer.start();
        baseUrl = "http://127.0.0.1:" + mockServer.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        if (mockServer != null) {
            mockServer.stop(0);
        }
    }

    @Test
    @DisplayName("协议支持判定仅匹配 SOAP_1_1 与 SOAP_1_2")
    void supports_soapProtocolsOnly() {
        assertTrue(adapter.supports(IntegrationProtocol.SOAP_1_1));
        assertTrue(adapter.supports(IntegrationProtocol.SOAP_1_2));
        assertFalse(adapter.supports(IntegrationProtocol.REST));
    }

    @Test
    @DisplayName("SOAP 1.1 应设置 SOAPAction 请求头并通过 XPath 提取响应字段")
    void execute_soap11_xpathExtract() {
        IntSystemEntity sys = buildSystem(baseUrl);
        IntEndpointEntity ep = new IntEndpointEntity();
        ep.setEndpointCode("erp_order_soap11");
        ep.setProtocol("SOAP_1_1");
        ep.setPath("/ws/soap11");
        ep.setSoapAction("urn:GetOrder");
        ep.setHeadersTemplate("{\"X-System\":\"{{sysName}}\"}");
        ep.setBodyTemplate("<req><id>{{id}}</id></req>");
        ep.setExtractRules("{\"orderNo\":\"//*[local-name()='OrderNo']\",\"status\":\"//*[local-name()='Status']\"}");

        ProtocolExecutionResult res = adapter.execute(new ProtocolExecutionContext(
                sys, ep,
                new AuthResolver.ResolvedAuth(Map.of("Authorization", "Bearer soap-tok"), Map.of()),
                Map.of("sysName", "ERP", "id", "100&200"),
                Map.of("X-Debug", "1", "X-User-Id", "forged")
        ));

        assertTrue(res.success());
        assertEquals(200, res.statusCode());
        assertEquals("\"urn:GetOrder\"", res.requestHeaders().get("SOAPAction"));
        assertEquals("Bearer soap-tok", res.requestHeaders().get("Authorization"));
        assertFalse(res.requestHeaders().containsKey("X-User-Id"));
        assertTrue(res.requestBody().contains("100&amp;200"), "XML 参数应自动转义");
        assertEquals("SO-2026", res.extractedData().get("orderNo"));
        assertEquals("PAID", res.extractedData().get("status"));
    }

    @Test
    @DisplayName("SOAP 1.2 应拼接 action 到 Content-Type 并自动将 Body 递归解析为 Map")
    void execute_soap12_autoBodyParse() {
        IntSystemEntity sys = buildSystem(baseUrl);
        IntEndpointEntity ep = new IntEndpointEntity();
        ep.setEndpointCode("crm_query_soap12");
        ep.setProtocol("SOAP_1_2");
        ep.setPath("ws/soap12");
        ep.setSoapAction("urn:QueryCustomer");
        ep.setBodyTemplate("<query/>");

        ProtocolExecutionResult res = adapter.execute(new ProtocolExecutionContext(
                sys, ep, new AuthResolver.ResolvedAuth(Map.of(), Map.of()), Map.of(), Map.of()));

        assertTrue(res.success());
        assertTrue(res.requestHeaders().get("Content-Type").contains("action=\"urn:QueryCustomer\""));
        Object queryResult = res.extractedData().get("QueryResult");
        assertInstanceOf(Map.class, queryResult);
        @SuppressWarnings("unchecked")
        Map<String, Object> queryMap = (Map<String, Object>) queryResult;
        @SuppressWarnings("unchecked")
        Map<String, Object> customerMap = (Map<String, Object>) queryMap.get("Customer");
        assertEquals("ACME", customerMap.get("Name"));
    }

    @Test
    @DisplayName("SOAP Fault（HTTP 200/500）、HTTP 302 重定向、XXE 防御及网络异常应正确处理")
    void execute_faultsRedirectXxeAndUnreachable() {
        IntSystemEntity sys = buildSystem(baseUrl);

        IntEndpointEntity fault200 = new IntEndpointEntity();
        fault200.setEndpointCode("fault_200");
        fault200.setProtocol("SOAP_1_1");
        fault200.setPath("/ws/fault200");
        ProtocolExecutionResult f200Res = adapter.execute(new ProtocolExecutionContext(
                sys, fault200, new AuthResolver.ResolvedAuth(Map.of(), Map.of()), Map.of(), Map.of()));
        assertFalse(f200Res.success());
        assertTrue(f200Res.errorMessage().contains("Invalid order id"));

        IntEndpointEntity fault500 = new IntEndpointEntity();
        fault500.setEndpointCode("fault_500");
        fault500.setProtocol("SOAP_1_2");
        fault500.setPath("/ws/fault500");
        ProtocolExecutionResult f500Res = adapter.execute(new ProtocolExecutionContext(
                sys, fault500, new AuthResolver.ResolvedAuth(Map.of(), Map.of()), Map.of(), Map.of()));
        assertFalse(f500Res.success());
        assertEquals(500, f500Res.statusCode());
        assertTrue(f500Res.errorMessage().contains("Backend unavailable"));

        IntEndpointEntity redirectEp = new IntEndpointEntity();
        redirectEp.setEndpointCode("soap_redirect");
        redirectEp.setProtocol("SOAP_1_1");
        redirectEp.setPath("/ws/redirect");
        ProtocolExecutionResult redirRes = adapter.execute(new ProtocolExecutionContext(
                sys, redirectEp, new AuthResolver.ResolvedAuth(Map.of(), Map.of()), Map.of(), Map.of()));
        assertFalse(redirRes.success());
        assertEquals(302, redirRes.statusCode());

        IntEndpointEntity xxeEp = new IntEndpointEntity();
        xxeEp.setEndpointCode("soap_xxe");
        xxeEp.setProtocol("SOAP_1_1");
        xxeEp.setPath("/ws/xxe");
        ProtocolExecutionResult xxeRes = adapter.execute(new ProtocolExecutionContext(
                sys, xxeEp, new AuthResolver.ResolvedAuth(Map.of(), Map.of()), Map.of(), Map.of()));
        assertTrue(xxeRes.extractedData().containsKey("rawXml"), "包含 DOCTYPE 的 XXE 响应应被 DOM 解析器拒绝并安全降级");

        IntSystemEntity unreachableSys = buildSystem("http://127.0.0.1:1");
        IntEndpointEntity unreachableEp = new IntEndpointEntity();
        unreachableEp.setEndpointCode("soap_down");
        unreachableEp.setProtocol("SOAP_1_1");
        unreachableEp.setPath("/ws");
        ProtocolExecutionResult downRes = adapter.execute(new ProtocolExecutionContext(
                unreachableSys, unreachableEp, new AuthResolver.ResolvedAuth(Map.of(), Map.of()), Map.of(), Map.of()));
        assertFalse(downRes.success());
        assertEquals(0, downRes.statusCode());
    }

    private IntSystemEntity buildSystem(String url) {
        IntSystemEntity sys = new IntSystemEntity();
        sys.setBaseUrl(url);
        sys.setTimeoutMs(5000);
        return sys;
    }

    private void writeResponse(com.sun.net.httpserver.HttpExchange exchange, int status, String ct, String body)
            throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", ct);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
