package com.cudx.cloud.runtime.tool;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 业务接口动态工具工厂单元测试。
 */
class BusinessIntegrationToolFactoryTest {

    @Test
    void toSafeToolNameShouldSanitizeSpecialCharsAndRespectMaxLength() {
        assertEquals("biz_erp_order_query", BusinessIntegrationToolFactory.toSafeToolName("erp-order.query"));
        String longCode = "a".repeat(80);
        String result = BusinessIntegrationToolFactory.toSafeToolName(longCode);
        assertTrue(result.startsWith("biz_"));
        assertEquals(60, result.length());
    }
}
