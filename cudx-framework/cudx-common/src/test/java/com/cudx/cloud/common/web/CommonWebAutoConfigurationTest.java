package com.cudx.cloud.common.web;

import org.junit.jupiter.api.Test;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;

import java.util.Map;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link CommonWebAutoConfiguration} 统一 API 路径前缀自动装配单元测试。
 */
class CommonWebAutoConfigurationTest {

    static class InspectablePathMatchConfigurer extends PathMatchConfigurer {
        Map<String, Predicate<Class<?>>> prefixes() {
            return super.getPathPrefixes();
        }
    }

    @RestController
    @RequestMapping("/system/users")
    static class StandardBizController {
    }

    @RestController
    static class RootMethodOnlyController {
    }

    @RestController
    @IgnoreApiPrefix
    @RequestMapping("/oauth2")
    static class IgnoredController {
    }

    @RestController
    @RequestMapping("/api/v2/chat")
    static class ExplicitV2Controller {
    }

    @RestController
    @RequestMapping("/api/v1/legacy")
    static class ExplicitV1Controller {
    }

    @Controller
    @RequestMapping("/login")
    static class ViewController {
    }

    @Test
    void shouldApplyPrefixToStandardRestControllersOnly() {
        CudxApiPrefixProperties properties = new CudxApiPrefixProperties();
        CommonWebAutoConfiguration config = new CommonWebAutoConfiguration(properties);

        assertTrue(config.shouldApplyApiPrefix(StandardBizController.class));
        assertTrue(config.shouldApplyApiPrefix(RootMethodOnlyController.class));
        assertFalse(config.shouldApplyApiPrefix(IgnoredController.class));
        assertFalse(config.shouldApplyApiPrefix(ExplicitV2Controller.class));
        assertFalse(config.shouldApplyApiPrefix(ExplicitV1Controller.class));
        assertFalse(config.shouldApplyApiPrefix(ViewController.class));
    }

    @Test
    void shouldSkipControllersOutsideBasePackage() {
        CudxApiPrefixProperties properties = new CudxApiPrefixProperties();
        properties.setBasePackage("com.other.company.");
        CommonWebAutoConfiguration config = new CommonWebAutoConfiguration(properties);

        assertFalse(config.shouldApplyApiPrefix(StandardBizController.class));
    }

    @Test
    void shouldNormalizePrefixProperly() {
        CudxApiPrefixProperties properties = new CudxApiPrefixProperties();
        properties.setPrefix("api/v1///");
        assertEquals("/api/v1", properties.normalizedPrefix());

        properties.setPrefix("   ");
        assertEquals("", properties.normalizedPrefix());

        properties.setPrefix("/");
        assertEquals("", properties.normalizedPrefix());
    }

    @Test
    void shouldRegisterAndSkipPrefixBasedOnEnabledFlag() {
        CudxApiPrefixProperties enabledProps = new CudxApiPrefixProperties();
        CommonWebAutoConfiguration enabledConfig = new CommonWebAutoConfiguration(enabledProps);
        InspectablePathMatchConfigurer enabledConfigurer = new InspectablePathMatchConfigurer();
        enabledConfig.configurePathMatch(enabledConfigurer);
        assertNotNull(enabledConfigurer.prefixes());
        assertTrue(enabledConfigurer.prefixes().containsKey("/api/v1"));

        CudxApiPrefixProperties disabledProps = new CudxApiPrefixProperties();
        disabledProps.setEnabled(false);
        CommonWebAutoConfiguration disabledConfig = new CommonWebAutoConfiguration(disabledProps);
        InspectablePathMatchConfigurer disabledConfigurer = new InspectablePathMatchConfigurer();
        disabledConfig.configurePathMatch(disabledConfigurer);
        assertTrue(disabledConfigurer.prefixes() == null || disabledConfigurer.prefixes().isEmpty());
    }
}
