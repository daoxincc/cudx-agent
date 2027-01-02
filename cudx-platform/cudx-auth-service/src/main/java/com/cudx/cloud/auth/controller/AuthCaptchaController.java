package com.cudx.cloud.auth.controller;

import com.cudx.cloud.auth.captcha.LoginCaptchaService;
import com.cudx.cloud.auth.captcha.LoginCaptchaService.CaptchaChallengeResponse;
import com.cudx.cloud.auth.captcha.LoginCaptchaService.CaptchaPolicyResponse;
import com.cudx.cloud.auth.captcha.LoginCaptchaService.CaptchaVerifyRequest;
import com.cudx.cloud.auth.captcha.LoginCaptchaService.CaptchaVerifyResponse;
import com.cudx.cloud.common.api.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 登录人机验证控制器（策略查询、滑块拼图签发与行为轨迹核验）。
 */
@Tag(name = "登录人机验证", description = "自托管行为式滑块拼图挑战签发与一次性凭证核验")
@RestController
@RequestMapping("/auth/captcha")
public class AuthCaptchaController {

    private final LoginCaptchaService captchaService;

    /**
     * 构造登录人机验证控制器。
     *
     * @param captchaService 登录人机验证服务
     */
    public AuthCaptchaController(LoginCaptchaService captchaService) {
        this.captchaService = captchaService;
    }

    /**
     * 查询当前生效的登录人机验证策略及本次是否必须触发验证。
     *
     * @param username 登录用户名（可选，供自适应模式查询失败计数）
     * @param request  HTTP 请求对象
     * @return 人机验证策略响应
     */
    @Operation(summary = "查询当前登录人机验证策略")
    @GetMapping("/policy")
    public R<CaptchaPolicyResponse> getPolicy(
            @RequestParam(value = "username", required = false) String username,
            HttpServletRequest request
    ) {
        return R.ok(captchaService.getPolicy(username, extractClientIp(request)));
    }

    /**
     * 生成一组新的行为式滑块拼图挑战。
     *
     * @param request HTTP 请求对象
     * @return 拼图挑战响应
     */
    @Operation(summary = "获取登录滑块拼图挑战")
    @PostMapping("/challenge")
    public R<CaptchaChallengeResponse> createChallenge(HttpServletRequest request) {
        return R.ok(captchaService.createChallenge(extractClientIp(request)));
    }

    /**
     * 校验用户滑块拼图拖动偏移与轨迹，通过后签发一次性登录验证票据。
     *
     * @param req     拼图核验请求体
     * @param request HTTP 请求对象
     * @return 一次性登录验证票据
     */
    @Operation(summary = "核验滑块拼图并签发一次性登录票据")
    @PostMapping("/verify")
    public R<CaptchaVerifyResponse> verifyChallenge(
            @RequestBody CaptchaVerifyRequest req,
            HttpServletRequest request
    ) {
        return R.ok(captchaService.verifyChallenge(req, extractClientIp(request)));
    }

    /**
     * 从网关透传头（{@code X-Real-IP} / {@code X-Forwarded-For}）或远端地址提取客户端真实 IP。
     *
     * @param request HTTP 请求对象
     * @return 客户端 IP
     */
    private String extractClientIp(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
