package com.cudx.cloud.integration.engine;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 外部接口模板参数提取单元测试。
 */
class TemplateRenderUtilTest {

    @Test
    void extractParamNamesShouldDeduplicateAndPreserveOrder() {
        List<String> params = TemplateRenderUtil.extractParamNames(
                "/orders/{{ orderId }}/items/{{itemCode}}",
                "{\"status\":\"{{status}}\",\"id\":\"{{orderId}}\"}",
                null,
                "{\"customer\":\"{{ customer.name }}\"}"
        );
        assertEquals(List.of("orderId", "itemCode", "status", "customer.name"), params);
    }

    @Test
    void extractParamNamesShouldReturnEmptyWhenNoPlaceholder() {
        assertTrue(TemplateRenderUtil.extractParamNames("/health", "{}").isEmpty());
        assertTrue(TemplateRenderUtil.extractParamNames().isEmpty());
    }
}
