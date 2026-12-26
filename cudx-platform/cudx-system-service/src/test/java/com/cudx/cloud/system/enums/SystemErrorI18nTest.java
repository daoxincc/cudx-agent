package com.cudx.cloud.system.enums;

import com.cudx.cloud.common.i18n.CudxI18nAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 系统管理服务错误码中英文资源完整性防漏翻单测。
 */
class SystemErrorI18nTest {

    private final MessageSource messageSource = new CudxI18nAutoConfiguration().cudxMessageSource();

    @Test
    void allSystemErrorCodesShouldHaveZhAndEnTranslations() {
        for (SystemErrorCode errorCode : SystemErrorCode.values()) {
            String zh = messageSource.getMessage(errorCode.messageCode(), new Object[]{"sample"}, null, Locale.SIMPLIFIED_CHINESE);
            String en = messageSource.getMessage(errorCode.messageCode(), new Object[]{"sample"}, null, Locale.US);
            assertNotNull(zh, "zh_CN translation missing for " + errorCode.messageCode());
            assertFalse(zh.isBlank(), "zh_CN translation blank for " + errorCode.messageCode());
            assertNotNull(en, "en_US translation missing for " + errorCode.messageCode());
            assertFalse(en.isBlank(), "en_US translation blank for " + errorCode.messageCode());
        }
    }
}
