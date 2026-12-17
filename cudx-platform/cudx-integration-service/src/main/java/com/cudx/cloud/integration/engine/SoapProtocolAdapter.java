package com.cudx.cloud.integration.engine;

import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.integration.entity.IntEndpointEntity;
import com.cudx.cloud.integration.entity.IntSystemEntity;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;
import java.io.StringReader;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SOAP 1.1 / SOAP 1.2 WebService 协议适配器（免重型 Axis/CXF 客户端依赖，原生兼容 Axis1 / Axis2 / Apache CXF / .NET WCF）。
 * <p>
 * 内置防 XXE 安全 XML 解析、自动识别 {@code <Fault>} 异常节点、支持 XPath 提取与 XML 自动转结构化 Map。
 */
@Slf4j
@Component
public class SoapProtocolAdapter implements ProtocolAdapter {

    private static final String SOAP_1_1_CONTENT_TYPE = "text/xml; charset=UTF-8";
    private static final String SOAP_1_2_CONTENT_TYPE = "application/soap+xml; charset=UTF-8";

    private final ObjectMapper objectMapper;

    public SoapProtocolAdapter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean supports(IntegrationProtocol protocol) {
        return protocol == IntegrationProtocol.SOAP_1_1 || protocol == IntegrationProtocol.SOAP_1_2;
    }

    @Override
    public ProtocolExecutionResult execute(ProtocolExecutionContext ctx) {
        long startMs = System.currentTimeMillis();
        IntSystemEntity system = ctx.system();
        IntEndpointEntity endpoint = ctx.endpoint();
        IntegrationProtocol protocol = IntegrationProtocol.parseOrDefault(endpoint.getProtocol());
        Map<String, Object> params = ctx.params() != null ? ctx.params() : Map.of();

        String requestUrl = buildSoapUrl(system.getBaseUrl(), endpoint.getPath(), params);
        Map<String, String> headers = buildSoapHeaders(ctx, protocol, params);
        String renderedXml = TemplateRenderUtil.renderXml(endpoint.getBodyTemplate(), params);

        int timeoutMs = (endpoint.getTimeoutMs() != null && endpoint.getTimeoutMs() > 0)
                ? endpoint.getTimeoutMs()
                : (system.getTimeoutMs() != null && system.getTimeoutMs() > 0 ? system.getTimeoutMs() : 15000);

        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(Math.min(timeoutMs, 10000)));
        factory.setReadTimeout(Duration.ofMillis(timeoutMs));
        RestClient client = RestClient.builder().requestFactory(factory).build();

        try {
            RestClient.RequestBodySpec spec = client.post().uri(requestUrl);
            headers.forEach(spec::header);
            String ct = headers.getOrDefault("Content-Type",
                    protocol == IntegrationProtocol.SOAP_1_2 ? SOAP_1_2_CONTENT_TYPE : SOAP_1_1_CONTENT_TYPE);
            spec.contentType(MediaType.parseMediaType(ct)).body(renderedXml);

            ResponseEntity<String> response = spec.retrieve().toEntity(String.class);
            int statusCode = response.getStatusCode().value();
            String responseXml = response.getBody() != null ? response.getBody() : "";
            long durationMs = Math.max(0L, System.currentTimeMillis() - startMs);

            return parseSoapResponse(new SoapResponseContext(
                    statusCode, requestUrl, headers, renderedXml, responseXml, endpoint.getExtractRules(), durationMs));
        } catch (RestClientResponseException ex) {
            long durationMs = Math.max(0L, System.currentTimeMillis() - startMs);
            String faultMsg = extractFaultString(ex.getResponseBodyAsString());
            String error = !faultMsg.isBlank()
                    ? "SOAP Fault: " + faultMsg
                    : "HTTP " + ex.getStatusCode().value() + ": " + ex.getStatusText();
            return new ProtocolExecutionResult(
                    false, ex.getStatusCode().value(), requestUrl, "POST", headers, renderedXml,
                    ex.getResponseBodyAsString(), Map.of(), error, durationMs
            );
        } catch (Exception ex) {
            long durationMs = Math.max(0L, System.currentTimeMillis() - startMs);
            log.warn("SOAP call failed for endpoint {}: {}", endpoint.getEndpointCode(), ex.getMessage());
            return new ProtocolExecutionResult(
                    false, 0, requestUrl, "POST", headers, renderedXml,
                    "", Map.of(), ex.getMessage() != null ? ex.getMessage() : "外部 SOAP 接口调用异常", durationMs
            );
        }
    }

    /**
     * SOAP 响应解析上下文。
     */
    private record SoapResponseContext(
            int statusCode,
            String requestUrl,
            Map<String, String> headers,
            String requestXml,
            String responseXml,
            String extractRulesJson,
            long durationMs
    ) {
    }

    private ProtocolExecutionResult parseSoapResponse(SoapResponseContext ctx) {
        int statusCode = ctx.statusCode();
        String requestUrl = ctx.requestUrl();
        Map<String, String> headers = ctx.headers();
        String requestXml = ctx.requestXml();
        String responseXml = ctx.responseXml();
        String extractRulesJson = ctx.extractRulesJson();
        long durationMs = ctx.durationMs();
        if (statusCode < 200 || statusCode >= 300) {
            String fault = extractFaultString(responseXml);
            return new ProtocolExecutionResult(
                    false, statusCode, requestUrl, "POST", headers, requestXml,
                    responseXml, Map.of(),
                    fault.isBlank() ? "SOAP 响应异常（HTTP " + statusCode + "）" : "SOAP Fault: " + fault,
                    durationMs
            );
        }
        try {
            Document doc = parseXmlSafely(responseXml);
            String fault = findFaultInDocument(doc);
            if (!fault.isBlank()) {
                return new ProtocolExecutionResult(
                        false, statusCode, requestUrl, "POST", headers, requestXml,
                        responseXml, Map.of(), "SOAP Fault: " + fault, durationMs
                );
            }
            Map<String, Object> extracted = extractXmlFields(doc, extractRulesJson);
            return new ProtocolExecutionResult(
                    true, statusCode, requestUrl, "POST", headers, requestXml,
                    responseXml, extracted, "", durationMs
            );
        } catch (Exception ex) {
            log.warn("Failed to parse SOAP XML response: {}", ex.getMessage());
            return new ProtocolExecutionResult(
                    true, statusCode, requestUrl, "POST", headers, requestXml,
                    responseXml, Map.of("rawXml", responseXml), "", durationMs
            );
        }
    }

    private String buildSoapUrl(String baseUrl, String pathTemplate, Map<String, Object> params) {
        String cleanBase = baseUrl != null ? baseUrl.trim() : "";
        String renderedPath = TemplateRenderUtil.render(pathTemplate, params).trim();
        if (renderedPath.startsWith("http://") || renderedPath.startsWith("https://")) {
            return renderedPath;
        }
        if (cleanBase.endsWith("/") && renderedPath.startsWith("/")) {
            return cleanBase.substring(0, cleanBase.length() - 1) + renderedPath;
        }
        if (!cleanBase.endsWith("/") && !renderedPath.isEmpty() && !renderedPath.startsWith("/")) {
            return cleanBase + "/" + renderedPath;
        }
        return cleanBase + renderedPath;
    }

    private Map<String, String> buildSoapHeaders(
            ProtocolExecutionContext ctx,
            IntegrationProtocol protocol,
            Map<String, Object> params
    ) {
        IntEndpointEntity endpoint = ctx.endpoint();
        Map<String, String> authHeaders = ctx.auth().headers();
        Map<String, String> extraHeaders = ctx.extraHeaders();
        Map<String, String> headers = new LinkedHashMap<>();
        String defaultCt = protocol == IntegrationProtocol.SOAP_1_2 ? SOAP_1_2_CONTENT_TYPE : SOAP_1_1_CONTENT_TYPE;
        String ct = (endpoint.getContentType() != null && !endpoint.getContentType().isBlank())
                ? endpoint.getContentType().trim()
                : defaultCt;
        String soapAction = endpoint.getSoapAction() != null ? endpoint.getSoapAction().trim() : "";
        if (protocol == IntegrationProtocol.SOAP_1_1) {
            headers.put("Content-Type", ct);
            headers.put("SOAPAction", "\"" + soapAction + "\"");
        } else {
            if (!soapAction.isBlank() && !ct.contains("action=")) {
                headers.put("Content-Type", ct + "; action=\"" + soapAction + "\"");
            } else {
                headers.put("Content-Type", ct);
            }
        }
        Map<String, String> tplHeaders = parseStringMap(endpoint.getHeadersTemplate());
        for (Map.Entry<String, String> entry : tplHeaders.entrySet()) {
            headers.put(entry.getKey(), TemplateRenderUtil.render(entry.getValue(), params));
        }
        if (authHeaders != null) {
            headers.putAll(authHeaders);
        }
        if (extraHeaders != null) {
            headers.putAll(extraHeaders);
        }
        return headers;
    }

    private Document parseXmlSafely(String xml) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        return factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
    }

    private String extractFaultString(String xml) {
        if (xml == null || xml.isBlank()) {
            return "";
        }
        try {
            return findFaultInDocument(parseXmlSafely(xml));
        } catch (Exception ex) {
            log.debug("Failed to parse SOAP fault XML: {}", ex.getMessage());
            return "";
        }
    }

    private String findFaultInDocument(Document doc) {
        NodeList faults = doc.getElementsByTagNameNS("*", "Fault");
        if (faults.getLength() == 0) {
            return "";
        }
        Element faultEl = (Element) faults.item(0);
        NodeList faultString = faultEl.getElementsByTagNameNS("*", "faultstring");
        if (faultString.getLength() > 0) {
            return faultString.item(0).getTextContent().trim();
        }
        NodeList textNodes = faultEl.getElementsByTagNameNS("*", "Text");
        if (textNodes.getLength() > 0) {
            return textNodes.item(0).getTextContent().trim();
        }
        return faultEl.getTextContent().trim();
    }

    private Map<String, Object> extractXmlFields(Document doc, String extractRulesJson) {
        Map<String, String> rules = parseStringMap(extractRulesJson);
        Map<String, Object> result = new LinkedHashMap<>();
        if (!rules.isEmpty()) {
            XPath xpath = XPathFactory.newInstance().newXPath();
            for (Map.Entry<String, String> entry : rules.entrySet()) {
                try {
                    String val = (String) xpath.evaluate(entry.getValue(), doc, XPathConstants.STRING);
                    result.put(entry.getKey(), val != null ? val.trim() : "");
                } catch (Exception ex) {
                    log.warn("Failed to evaluate XPath '{}': {}", entry.getValue(), ex.getMessage());
                    result.put(entry.getKey(), null);
                }
            }
            return result;
        }
        NodeList bodies = doc.getElementsByTagNameNS("*", "Body");
        if (bodies.getLength() > 0) {
            Node body = bodies.item(0);
            NodeList children = body.getChildNodes();
            for (int i = 0; i < children.getLength(); i++) {
                Node child = children.item(i);
                if (child.getNodeType() == Node.ELEMENT_NODE) {
                    result.put(localName(child), elementToObject((Element) child));
                }
            }
        }
        return result;
    }

    private Object elementToObject(Element element) {
        Map<String, Object> map = new LinkedHashMap<>();
        NodeList children = element.getChildNodes();
        boolean hasChildElement = false;
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child.getNodeType() == Node.ELEMENT_NODE) {
                hasChildElement = true;
                map.put(localName(child), elementToObject((Element) child));
            }
        }
        if (!hasChildElement) {
            return element.getTextContent() != null ? element.getTextContent().trim() : "";
        }
        return map;
    }

    private String localName(Node node) {
        return node.getLocalName() != null ? node.getLocalName() : node.getNodeName();
    }

    private Map<String, String> parseStringMap(String json) {
        if (json == null || json.isBlank() || "{}".equals(json.trim())) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, String>>() {});
        } catch (Exception ex) {
            log.warn("Failed to parse SOAP headers/extract JSON: {}", ex.getMessage());
            return Map.of();
        }
    }
}
