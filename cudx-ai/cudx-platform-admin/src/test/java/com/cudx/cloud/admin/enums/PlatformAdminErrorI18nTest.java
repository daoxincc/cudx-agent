package com.cudx.cloud.admin.enums;

import com.cudx.cloud.common.i18n.CudxI18nAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * AI 治理控制台错误码中英文资源完整性防漏翻单测。
 */
class PlatformAdminErrorI18nTest {

    private final MessageSource messageSource = new CudxI18nAutoConfiguration().cudxMessageSource();

    @Test
    void allPlatformAdminErrorCodesShouldHaveZhAndEnTranslations() {
        for (PlatformAdminErrorCode errorCode : PlatformAdminErrorCode.values()) {
            String zh = messageSource.getMessage(errorCode.messageCode(), new Object[]{"arg0", "arg1", "arg2"}, null, Locale.SIMPLIFIED_CHINESE);
            String en = messageSource.getMessage(errorCode.messageCode(), new Object[]{"arg0", "arg1", "arg2"}, null, Locale.US);
            assertNotNull(zh, "zh_CN translation missing for " + errorCode.messageCode());
            assertFalse(zh.isBlank(), "zh_CN translation blank for " + errorCode.messageCode());
            assertNotNull(en, "en_US translation missing for " + errorCode.messageCode());
            assertFalse(en.isBlank(), "en_US translation blank for " + errorCode.messageCode());
        }
    }
}
