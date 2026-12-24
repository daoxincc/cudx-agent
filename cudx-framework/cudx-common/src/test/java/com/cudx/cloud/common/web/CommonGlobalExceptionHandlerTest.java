package com.cudx.cloud.common.web;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.server.ResponseStatusException;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@link CommonGlobalExceptionHandler} 全局异常处理单元测试。
 */
class CommonGlobalExceptionHandlerTest {

    private final CommonGlobalExceptionHandler handler = new CommonGlobalExceptionHandler();

    @SuppressWarnings("unused")
    private void dummyTarget(String param) {
    }

    @Test
    @DisplayName("业务异常与 ResponseStatusException 应返回对应 HTTP 状态与 R 契约，SSE 场景返回 null")
    void handleBusinessAndResponseStatus() {
        MockHttpServletResponse resp = new MockHttpServletResponse();
        ResponseEntity<R<Void>> bizRes = handler.handleBusiness(new BusinessException(404, "资源不存在"), resp);
        assertNotNull(bizRes);
        assertEquals(HttpStatus.NOT_FOUND, bizRes.getStatusCode());
        assertEquals(404, bizRes.getBody().code());
        assertEquals("资源不存在", bizRes.getBody().message());

        // 非标准 HTTP 状态码回退 400
        ResponseEntity<R<Void>> fallbackRes = handler.handleBusiness(new BusinessException(9999, "自定义错误"), null);
        assertEquals(HttpStatus.BAD_REQUEST, fallbackRes.getStatusCode());

        // SSE 响应不写 JSON 体
        MockHttpServletResponse sseResp = new MockHttpServletResponse();
        sseResp.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
        assertNull(handler.handleBusiness(new BusinessException(403, "禁止访问"), sseResp));
        assertEquals(403, sseResp.getStatus());

        MockHttpServletResponse statusResp = new MockHttpServletResponse();
        ResponseEntity<R<Void>> rseRes = handler.handleResponseStatus(
                new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "请求过于频繁"), statusResp);
        assertNotNull(rseRes);
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, rseRes.getStatusCode());
        assertEquals("请求过于频繁", rseRes.getBody().message());

        MockHttpServletResponse sseRseResp = new MockHttpServletResponse();
        sseRseResp.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
        assertNull(handler.handleResponseStatus(new ResponseStatusException(HttpStatus.BAD_GATEWAY), sseRseResp));
        assertEquals(502, sseRseResp.getStatus());
    }

    @Test
    @DisplayName("参数校验、客户端请求错误、异步断连与未预期异常应正确响应")
    void handleValidationBadRequestAsyncAndUnexpected() throws Exception {
        handler.handleAsyncDisconnect(new AsyncRequestTimeoutException());

        Method method = getClass().getDeclaredMethod("dummyTarget", String.class);
        MethodParameter mp = new MethodParameter(method, 0);
        BeanPropertyBindingResult bindingResult = new BeanPropertyBindingResult(new Object(), "req");
        bindingResult.addError(new FieldError("req", "username", "不能为空"));
        ResponseEntity<R<Void>> valRes = handler.handleValidation(new MethodArgumentNotValidException(mp, bindingResult));
        assertEquals(HttpStatus.BAD_REQUEST, valRes.getStatusCode());
        assertEquals("username: 不能为空", valRes.getBody().message());

        ResponseEntity<R<Void>> badArg = handler.handleBadRequest(new IllegalArgumentException("非法参数"));
        assertEquals("非法参数", badArg.getBody().message());

        ResponseEntity<R<Void>> missingParam = handler.handleBadRequest(
                new MissingServletRequestParameterException("id", "String"));
        assertEquals("请求参数格式不正确", missingParam.getBody().message());

        MockHttpServletResponse normalResp = new MockHttpServletResponse();
        ResponseEntity<R<Void>> err500 = handler.handleUnexpected(new RuntimeException("db error"), normalResp);
        assertNotNull(err500);
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, err500.getStatusCode());
        assertEquals(500, err500.getBody().code());

        MockHttpServletResponse committedResp = new MockHttpServletResponse();
        committedResp.setCommitted(true);
        assertNull(handler.handleUnexpected(new RuntimeException("stream broke"), committedResp));
    }
}
