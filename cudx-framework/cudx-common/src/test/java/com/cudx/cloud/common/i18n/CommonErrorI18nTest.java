package com.cudx.cloud.common.i18n;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.exception.CommonErrorCode;
import com.cudx.cloud.common.web.CommonGlobalExceptionHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.ObjectMapper;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 公共错误码契约（{@code R.messageCode}）、中英文资源包完整性及全局异常处理器国际化单测。
 */
class CommonErrorI18nTest {

    private final MessageSource messageSource = new CudxI18nAutoConfiguration().cudxMessageSource();
    private final CommonGlobalExceptionHandler handler = new CommonGlobalExceptionHandler(messageSource);
    private final ObjectMapper objectMapper = new ObjectMapper();

    @AfterEach
    void tearDown() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void allCommonErrorCodesShouldHaveZhAndEnTranslations() {
        for (CommonErrorCode errorCode : CommonErrorCode.values()) {
            String zh = messageSource.getMessage(
                    errorCode.messageCode(), new Object[]{"example.com"}, null, Locale.SIMPLIFIED_CHINESE);
            String en = messageSource.getMessage(
                    errorCode.messageCode(), new Object[]{"example.com"}, null, Locale.US);
            assertNotNull(zh, "zh_CN translation missing for " + errorCode.messageCode());
            assertFalse(zh.isBlank(), "zh_CN translation blank for " + errorCode.messageCode());
            assertNotNull(en, "en_US translation missing for " + errorCode.messageCode());
            assertFalse(en.isBlank(), "en_US translation blank for " + errorCode.messageCode());
        }
    }

    @Test
    void handleBusinessShouldResolveEnglishAndChineseWithMessageCode() {
        BusinessException ex = BusinessException.of(CommonErrorCode.URL_HOST_UNRESOLVABLE_DETAIL, "bad.host");

        LocaleContextHolder.setLocale(Locale.US);
        ResponseEntity<R<Void>> enResp = handler.handleBusiness(ex, null);
        assertNotNull(enResp);
        assertEquals(400, enResp.getStatusCode().value());
        assertNotNull(enResp.getBody());
        assertEquals("common.url.host_unresolvable_detail", enResp.getBody().messageCode());
        assertEquals("Unable to resolve target host address: bad.host", enResp.getBody().message());

        LocaleContextHolder.setLocale(Locale.SIMPLIFIED_CHINESE);
        ResponseEntity<R<Void>> zhResp = handler.handleBusiness(ex, null);
        assertNotNull(zhResp);
        assertNotNull(zhResp.getBody());
        assertEquals("common.url.host_unresolvable_detail", zhResp.getBody().messageCode());
        assertEquals("无法解析目标主机地址: bad.host", zhResp.getBody().message());
    }

    @Test
    void handleLegacyBusinessExceptionShouldFallbackMessageCodeByStatus() {
        BusinessException ex = BusinessException.notFound("记录不存在");
        ResponseEntity<R<Void>> resp = handler.handleBusiness(ex, null);
        assertNotNull(resp);
        assertNotNull(resp.getBody());
        assertEquals(CommonErrorCode.NOT_FOUND.messageCode(), resp.getBody().messageCode());
        assertEquals("记录不存在", resp.getBody().message());
    }

    @Test
    void responseRecordShouldOmitNullMessageCodeOnSuccessAndIncludeOnFailure() {
        String okJson = objectMapper.writeValueAsString(R.ok("hello"));
        assertFalse(okJson.contains("messageCode"));

        String failJson = objectMapper.writeValueAsString(
                R.fail(403, CommonErrorCode.AUTH_PERMISSION_DENIED.messageCode(), "Permission denied"));
        assertTrue(failJson.contains("\"messageCode\":\"common.auth.permission_denied\""));
        assertTrue(failJson.contains("\"message\":\"Permission denied\""));
    }

    @Test
    void parseAcceptLanguageShouldHandleCommonHeadersAndFallback() {
        assertEquals(Locale.US, CudxLocaleSupport.parseAcceptLanguage("en-US,en;q=0.9,zh-CN;q=0.8"));
        assertEquals(Locale.US, CudxLocaleSupport.parseAcceptLanguage("en"));
        assertEquals(Locale.SIMPLIFIED_CHINESE, CudxLocaleSupport.parseAcceptLanguage("zh-CN"));
        assertEquals(Locale.SIMPLIFIED_CHINESE, CudxLocaleSupport.parseAcceptLanguage(""));
        assertEquals(Locale.SIMPLIFIED_CHINESE, CudxLocaleSupport.parseAcceptLanguage("invalid;;;header"));
    }
}
