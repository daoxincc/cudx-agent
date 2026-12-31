package com.cudx.cloud.job.enums;

import com.cudx.cloud.common.i18n.CudxI18nAutoConfiguration;
import com.cudx.cloud.job.dto.JobInfoSaveRequest;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.context.MessageSource;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 定时任务服务错误码中英文资源完整性防漏翻单测。
 */
class JobErrorI18nTest {

    private final MessageSource messageSource = new CudxI18nAutoConfiguration().cudxMessageSource();

    @Test
    void allJobErrorCodesShouldHaveZhAndEnTranslations() {
        for (JobErrorCode errorCode : JobErrorCode.values()) {
            String zh = messageSource.getMessage(errorCode.messageCode(), new Object[]{"arg0"}, null, Locale.SIMPLIFIED_CHINESE);
            String en = messageSource.getMessage(errorCode.messageCode(), new Object[]{"arg0"}, null, Locale.US);
            assertNotNull(zh, "zh_CN translation missing for " + errorCode.messageCode());
            assertFalse(zh.isBlank(), "zh_CN translation blank for " + errorCode.messageCode());
            assertNotNull(en, "en_US translation missing for " + errorCode.messageCode());
            assertFalse(en.isBlank(), "en_US translation blank for " + errorCode.messageCode());
        }
    }

    /** 按请求语言解析全部必填字段提示，不允许返回未翻译的键或固定中文。 */
    @Test
    void localizesRequiredFields() {
        var previous = LocaleContextHolder.getLocaleContext();
        try (var validator = new LocalValidatorFactoryBean()) {
            validator.setValidationMessageSource(messageSource);
            validator.afterPropertiesSet();
            for (Locale locale : java.util.List.of(Locale.US, Locale.SIMPLIFIED_CHINESE)) {
                LocaleContextHolder.setLocale(locale);
                var errors = validator.validate(new JobInfoSaveRequest());
                assertEquals(4, errors.size());
                for (var error : errors) {
                    String template = error.getMessageTemplate();
                    String key = template.substring(1, template.length() - 1);
                    assertEquals(messageSource.getMessage(key, null, locale), error.getMessage());
                }
            }
        } finally {
            LocaleContextHolder.setLocaleContext(previous);
        }
    }
}
