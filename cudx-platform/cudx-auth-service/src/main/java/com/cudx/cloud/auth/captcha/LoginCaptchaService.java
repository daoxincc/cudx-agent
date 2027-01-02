package com.cudx.cloud.auth.captcha;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cudx.cloud.auth.config.AuthCaptchaProperties;
import com.cudx.cloud.auth.entity.OAuth2RegisteredClientEntity;
import com.cudx.cloud.auth.enums.AuthErrorCode;
import com.cudx.cloud.auth.enums.LoginCaptchaMode;
import com.cudx.cloud.auth.mapper.OAuth2RegisteredClientMapper;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.util.UuidV7Util;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Locale;

/**
 * 登录人机验证核心服务（策略判定、拼图挑战签发、行为轨迹核验、一次性登录票据消费与自适应失败计数）。
 * <p>
 * 遵循 Fail-Closed 安全基线：当策略要求人机验证但缓存不可用时，拒绝签发或拒绝登录，绝不静默降级放行。
 */
@Slf4j
@Service
public class LoginCaptchaService {

    private static final String CHALLENGE_KEY_PREFIX = "cudx:auth:captcha:challenge:";
    private static final String TOKEN_KEY_PREFIX = "cudx:auth:captcha:token:";
    private static final String RATE_KEY_PREFIX = "cudx:auth:captcha:rate:";
    private static final String FAIL_IP_KEY_PREFIX = "cudx:auth:login-fail:ip:";
    private static final String FAIL_USER_KEY_PREFIX = "cudx:auth:login-fail:user:";
    private static final int MIN_TRAIL_POINTS = 3;
    private static final String VALUE_SEPARATOR = "|";

    private final SliderCaptchaGenerator generator;
    private final StringRedisTemplate redisTemplate;
    private final AuthCaptchaProperties properties;
    private final OAuth2RegisteredClientMapper clientMapper;
    private final String defaultWebClientId;

    /**
     * 当前登录人机验证策略响应。
     *
     * @param mode          当前生效模式（ALWAYS / ADAPTIVE / DISABLED）
     * @param required      本次登录是否需要弹出人机验证
     * @param failThreshold 自适应模式连续失败触发阈值
     */
    public record CaptchaPolicyResponse(
            String mode,
            boolean required,
            int failThreshold
    ) {
    }

    /**
     * 拼图挑战响应体（不含真实答案 X 坐标）。
     *
     * @param captchaId        挑战唯一标识（UUIDv7）
     * @param backgroundImage  带缺口背景图 Base64 Data URI
     * @param sliderImage      拼图滑块图 Base64 Data URI
     * @param canvasWidth      画布宽度（像素）
     * @param canvasHeight     画布高度（像素）
     * @param sliderSize       滑块图片尺寸（像素）
     * @param sliderY          滑块垂直偏移坐标（像素）
     * @param expiresInSeconds 挑战有效期（秒）
     */
    public record CaptchaChallengeResponse(
            String captchaId,
            String backgroundImage,
            String sliderImage,
            int canvasWidth,
            int canvasHeight,
            int sliderSize,
            int sliderY,
            long expiresInSeconds
    ) {
    }

    /**
     * 滑块拖动轨迹采样点。
     *
     * @param x 相对起点 X 偏移（像素）
     * @param y 相对起点 Y 偏移（像素）
     * @param t 相对起始时间偏移（毫秒）
     */
    public record TrailPoint(int x, int y, long t) {
    }

    /**
     * 拼图核验请求体。
     *
     * @param captchaId  挑战 ID
     * @param offsetX    用户最终滑动水平偏移量（像素）
     * @param durationMs 拖动耗时（毫秒）
     * @param trail      拖动轨迹采样点（用于基础防脚本直线匀速检测）
     */
    public record CaptchaVerifyRequest(
            String captchaId,
            Integer offsetX,
            Long durationMs,
            List<TrailPoint> trail
    ) {
    }

    /**
     * 拼图核验成功返回的一次性登录验证票据。
     *
     * @param captchaToken     一次性登录校验票据
     * @param expiresInSeconds 票据有效期（秒）
     */
    public record CaptchaVerifyResponse(
            String captchaToken,
            long expiresInSeconds
    ) {
    }

    /**
     * 当前生效的动态人机验证配置快照。
     *
     * @param mode          生效模式
     * @param failThreshold 自适应失败阈值
     */
    public record EffectiveCaptchaPolicy(
            LoginCaptchaMode mode,
            int failThreshold
    ) {
    }

    /**
     * 构造登录人机验证服务。
     *
     * @param generator          滑块拼图渲染器
     * @param redisTemplate      Redis 字符串操作模板
     * @param properties         人机验证基础配置属性
     * @param clientMapper       注册客户端持久化接口
     * @param defaultWebClientId 默认 Web 客户端 ID
     */
    @SuppressWarnings("java:S107")
    public LoginCaptchaService(
            SliderCaptchaGenerator generator,
            StringRedisTemplate redisTemplate,
            AuthCaptchaProperties properties,
            OAuth2RegisteredClientMapper clientMapper,
            @Value("${cudx.oauth2.default-web-client-id:cudx-web}") String defaultWebClientId
    ) {
        this.generator = generator;
        this.redisTemplate = redisTemplate;
        this.properties = properties;
        this.clientMapper = clientMapper;
        this.defaultWebClientId = defaultWebClientId.trim();
    }

    /**
     * 查询当前登录页人机验证策略及本次是否必须触发验证。
     *
     * @param username 登录用户名（可选，用于自适应模式检查账号连续失败数）
     * @param clientIp 客户端真实 IP
     * @return 人机验证策略响应
     */
    public CaptchaPolicyResponse getPolicy(String username, String clientIp) {
        EffectiveCaptchaPolicy policy = resolveEffectivePolicy();
        boolean required = isCaptchaRequired(policy, username, clientIp);
        return new CaptchaPolicyResponse(policy.mode().name(), required, policy.failThreshold());
    }

    /**
     * 签发一组新的行为式滑块拼图挑战，并按客户端 IP 施加获取频控。
     *
     * @param clientIp 客户端真实 IP
     * @return 拼图挑战响应
     */
    public CaptchaChallengeResponse createChallenge(String clientIp) {
        String normalizedIp = normalizeIp(clientIp);
        enforceRateLimit(normalizedIp);

        SliderCaptchaGenerator.GeneratedPuzzle puzzle = generator.generate();
        String captchaId = UuidV7Util.nextId().toString();
        long ttlSeconds = Math.max(30L, properties.getChallengeTtlSeconds());
        String key = challengeKey(captchaId);
        String payload = puzzle.targetX() + VALUE_SEPARATOR + normalizedIp;

        try {
            redisTemplate.opsForValue().set(key, payload, Duration.ofSeconds(ttlSeconds));
        } catch (Exception ex) {
            log.error("写入人机验证拼图挑战缓存失败: ip={}, err={}", normalizedIp, ex.getMessage());
            // 安全验证服务暂不可用，请稍后重试
            throw BusinessException.of(AuthErrorCode.CAPTCHA_SERVICE_UNAVAILABLE);
        }

        return new CaptchaChallengeResponse(
                captchaId,
                puzzle.backgroundImage(),
                puzzle.sliderImage(),
                puzzle.canvasWidth(),
                puzzle.canvasHeight(),
                puzzle.sliderSize(),
                puzzle.sliderY(),
                ttlSeconds
        );
    }

    /**
     * 核验用户滑动拼图结果；无论成功或失败均立即销毁本次挑战，校验通过后签发一次性登录票据。
     *
     * @param req      拼图核验请求
     * @param clientIp 客户端真实 IP
     * @return 一次性登录验证票据
     */
    public CaptchaVerifyResponse verifyChallenge(CaptchaVerifyRequest req, String clientIp) {
        if (req == null || req.captchaId() == null || req.captchaId().isBlank() || req.offsetX() == null) {
            // 人机验证未通过或已过期，请重新验证
            throw BusinessException.of(AuthErrorCode.CAPTCHA_INVALID_OR_EXPIRED);
        }
        String normalizedIp = normalizeIp(clientIp);
        String stored = consumeRedisValue(challengeKey(req.captchaId().trim()));
        if (stored == null || stored.isBlank()) {
            // 人机验证未通过或已过期，请重新验证
            throw BusinessException.of(AuthErrorCode.CAPTCHA_INVALID_OR_EXPIRED);
        }

        int sep = stored.indexOf(VALUE_SEPARATOR);
        if (sep <= 0) {
            // 人机验证未通过或已过期，请重新验证
            throw BusinessException.of(AuthErrorCode.CAPTCHA_INVALID_OR_EXPIRED);
        }
        int expectedX;
        try {
            expectedX = Integer.parseInt(stored.substring(0, sep));
        } catch (NumberFormatException ex) {
            // 人机验证未通过或已过期，请重新验证
            throw BusinessException.of(AuthErrorCode.CAPTCHA_INVALID_OR_EXPIRED);
        }
        String boundIp = stored.substring(sep + 1);
        if (!boundIp.equals(normalizedIp)) {
            log.warn("人机验证挑战与提交来源 IP 不一致，已拒绝: expectedIp={}, actualIp={}", boundIp, normalizedIp);
            // 人机验证未通过或已过期，请重新验证
            throw BusinessException.of(AuthErrorCode.CAPTCHA_INVALID_OR_EXPIRED);
        }

        int tolerance = Math.max(2, properties.getTolerancePx());
        if (Math.abs(req.offsetX() - expectedX) > tolerance) {
            // 人机验证未通过或已过期，请重新验证
            throw BusinessException.of(AuthErrorCode.CAPTCHA_INVALID_OR_EXPIRED);
        }
        if (!isHumanBehaviorPlausible(req.durationMs(), req.trail())) {
            log.warn("人机验证行为特征异常，已拒绝: ip={}, durationMs={}", normalizedIp, req.durationMs());
            // 人机验证未通过或已过期，请重新验证
            throw BusinessException.of(AuthErrorCode.CAPTCHA_INVALID_OR_EXPIRED);
        }

        String captchaToken = UuidV7Util.nextId().toString();
        long tokenTtl = Math.max(15L, properties.getTokenTtlSeconds());
        try {
            redisTemplate.opsForValue().set(tokenKey(captchaToken), normalizedIp, Duration.ofSeconds(tokenTtl));
        } catch (Exception ex) {
            log.error("签发人机验证一次性票据失败: ip={}, err={}", normalizedIp, ex.getMessage());
            // 安全验证服务暂不可用，请稍后重试
            throw BusinessException.of(AuthErrorCode.CAPTCHA_SERVICE_UNAVAILABLE);
        }

        return new CaptchaVerifyResponse(captchaToken, tokenTtl);
    }

    /**
     * 在登录认证前按当前动态策略强制校验并原子消费一次性人机验证票据。
     *
     * @param username     登录用户名
     * @param captchaToken 前端提交的一次性人机验证票据
     * @param clientIp     客户端真实 IP
     */
    public void requireAndConsumeTokenIfNeeded(String username, String captchaToken, String clientIp) {
        EffectiveCaptchaPolicy policy = resolveEffectivePolicy();
        if (!isCaptchaRequired(policy, username, clientIp)) {
            return;
        }
        if (captchaToken == null || captchaToken.isBlank()) {
            // 请先完成人机验证
            throw BusinessException.of(AuthErrorCode.CAPTCHA_REQUIRED);
        }
        String normalizedIp = normalizeIp(clientIp);
        String boundIp = consumeRedisValue(tokenKey(captchaToken.trim()));
        if (boundIp == null || !boundIp.equals(normalizedIp)) {
            // 人机验证未通过或已过期，请重新验证
            throw BusinessException.of(AuthErrorCode.CAPTCHA_INVALID_OR_EXPIRED);
        }
    }

    /**
     * 记录一次账号密码校验失败（供自适应模式累计触发人机验证）。
     *
     * @param username 登录用户名
     * @param clientIp 客户端真实 IP
     */
    public void recordLoginFailure(String username, String clientIp) {
        Duration window = Duration.ofSeconds(Math.max(60L, properties.getFailWindowSeconds()));
        try {
            incrementWithTtl(failIpKey(normalizeIp(clientIp)), window);
            if (username != null && !username.isBlank()) {
                incrementWithTtl(failUserKey(normalizeUsername(username)), window);
            }
        } catch (Exception ex) {
            log.warn("写入登录失败计数缓存异常，已忽略: username={}, err={}", username, ex.getMessage());
        }
    }

    /**
     * 登录成功后清理该账号的连续失败计数。
     *
     * @param username 登录用户名
     * @param clientIp 客户端真实 IP
     */
    public void clearLoginFailures(String username, String clientIp) {
        try {
            if (username != null && !username.isBlank()) {
                redisTemplate.delete(failUserKey(normalizeUsername(username)));
            }
            redisTemplate.delete(failIpKey(normalizeIp(clientIp)));
        } catch (Exception ex) {
            log.warn("清理登录失败计数缓存异常，已忽略: username={}, err={}", username, ex.getMessage());
        }
    }

    /**
     * 解析当前生效的登录人机验证策略（环境变量强制覆盖 > 数据库动态配置 > 默认属性回退）。
     *
     * @return 生效策略
     */
    public EffectiveCaptchaPolicy resolveEffectivePolicy() {
        int fallbackThreshold = Math.max(1, properties.getDefaultFailThreshold());
        LoginCaptchaMode fallbackMode = properties.getDefaultMode() != null
                ? properties.getDefaultMode() : LoginCaptchaMode.ALWAYS;

        String overrideRaw = properties.getForceOverrideMode();
        if (overrideRaw != null && !overrideRaw.isBlank()) {
            LoginCaptchaMode overrideMode = LoginCaptchaMode.fromCode(overrideRaw, null);
            if (overrideMode != null) {
                return new EffectiveCaptchaPolicy(overrideMode, fallbackThreshold);
            }
        }

        if (clientMapper != null) {
            try {
                OAuth2RegisteredClientEntity entity = clientMapper.selectOne(
                        new QueryWrapper<OAuth2RegisteredClientEntity>()
                                .select("login_captcha_mode", "login_captcha_fail_threshold")
                                .eq("client_id", defaultWebClientId)
                                .eq("enabled", true)
                );
                if (entity != null) {
                    LoginCaptchaMode mode = LoginCaptchaMode.fromCode(entity.getLoginCaptchaMode(), fallbackMode);
                    int threshold = entity.getLoginCaptchaFailThreshold() != null
                            && entity.getLoginCaptchaFailThreshold() > 0
                            ? entity.getLoginCaptchaFailThreshold()
                            : fallbackThreshold;
                    return new EffectiveCaptchaPolicy(mode, threshold);
                }
            } catch (Exception ex) {
                log.warn("读取数据库人机验证动态策略失败，回退至默认策略: clientId={}, err={}",
                        defaultWebClientId, ex.getMessage());
            }
        }
        return new EffectiveCaptchaPolicy(fallbackMode, fallbackThreshold);
    }

    /**
     * 判断本次登录请求是否需要人机验证。
     *
     * @param policy   生效策略
     * @param username 登录用户名
     * @param clientIp 客户端真实 IP
     * @return {@code true} 表示必须验证
     */
    private boolean isCaptchaRequired(EffectiveCaptchaPolicy policy, String username, String clientIp) {
        if (policy.mode() == LoginCaptchaMode.ALWAYS) {
            return true;
        }
        if (policy.mode() == LoginCaptchaMode.DISABLED) {
            return false;
        }
        // ADAPTIVE 模式：账号或 IP 任一连续失败次数达到阈值即强制验证；缓存不可用时按 Fail-Closed 返回 true
        int threshold = Math.max(1, policy.failThreshold());
        try {
            long ipFails = readCounter(failIpKey(normalizeIp(clientIp)));
            if (ipFails >= threshold) {
                return true;
            }
            if (username != null && !username.isBlank()) {
                long userFails = readCounter(failUserKey(normalizeUsername(username)));
                return userFails >= threshold;
            }
            return false;
        } catch (Exception ex) {
            log.warn("查询自适应登录失败计数异常，按安全基线强制要求人机验证: err={}", ex.getMessage());
            return true;
        }
    }

    /**
     * 校验滑动行为基础特征（耗时区间与采样点基本合理性，拦截纯脚本瞬间直传）。
     *
     * @param durationMs 拖动耗时（毫秒）
     * @param trail      拖动轨迹点列表
     * @return {@code true} 表示符合人工拖动特征
     */
    private boolean isHumanBehaviorPlausible(Long durationMs, List<TrailPoint> trail) {
        if (durationMs == null
                || durationMs < properties.getMinDurationMs()
                || durationMs > properties.getMaxDurationMs()) {
            return false;
        }
        if (trail == null || trail.size() < MIN_TRAIL_POINTS) {
            return false;
        }
        long lastT = -1L;
        for (TrailPoint point : trail) {
            if (point == null || point.t() < lastT) {
                return false;
            }
            lastT = point.t();
        }
        return true;
    }

    /**
     * 按来源 IP 对获取拼图挑战施加固定窗口频率限制。
     *
     * @param normalizedIp 归一化后的客户端 IP
     */
    private void enforceRateLimit(String normalizedIp) {
        int limit = Math.max(5, properties.getRateLimitPerMinute());
        try {
            long count = incrementWithTtl(rateKey(normalizedIp), Duration.ofMinutes(1));
            if (count > limit) {
                log.warn("来源 IP 获取人机验证过于频繁，已限流拦截: ip={}, count={}", normalizedIp, count);
                // 获取验证过于频繁，请稍后再试
                throw BusinessException.of(AuthErrorCode.CAPTCHA_RATE_LIMITED);
            }
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("校验人机验证获取频控失败: ip={}, err={}", normalizedIp, ex.getMessage());
            // 安全验证服务暂不可用，请稍后重试
            throw BusinessException.of(AuthErrorCode.CAPTCHA_SERVICE_UNAVAILABLE);
        }
    }

    /**
     * 原子读取并删除指定缓存键（用于一次性挑战与一次性登录票据消费）。
     *
     * @param key Redis Key
     * @return 删除前的值，不存在时返回 {@code null}
     */
    private String consumeRedisValue(String key) {
        try {
            return redisTemplate.opsForValue().getAndDelete(key);
        } catch (Exception ex) {
            log.error("消费人机验证缓存凭证失败: key={}, err={}", key, ex.getMessage());
            // 安全验证服务暂不可用，请稍后重试
            throw BusinessException.of(AuthErrorCode.CAPTCHA_SERVICE_UNAVAILABLE);
        }
    }

    /**
     * 原子自增计数器并在首次写入时设置过期时间。
     *
     * @param key Redis Key
     * @param ttl 过期时间
     * @return 自增后的计数值
     */
    private long incrementWithTtl(String key, Duration ttl) {
        Long count = redisTemplate.opsForValue().increment(key);
        long value = count != null ? count : 1L;
        if (value == 1L) {
            redisTemplate.expire(key, ttl);
        }
        return value;
    }

    /**
     * 读取 Redis 计数值，不存在或非法时返回 0。
     *
     * @param key Redis Key
     * @return 计数值
     */
    private long readCounter(String key) {
        String raw = redisTemplate.opsForValue().get(key);
        if (raw == null || raw.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    /**
     * 归一化客户端 IP，空值回退为 {@code unknown}。
     *
     * @param clientIp 原始客户端 IP
     * @return 归一化 IP
     */
    private String normalizeIp(String clientIp) {
        if (clientIp == null || clientIp.isBlank()) {
            return "unknown";
        }
        return clientIp.trim();
    }

    /**
     * 归一化用户名（去首尾空白并转小写）用于失败计数键。
     *
     * @param username 原始用户名
     * @return 归一化用户名
     */
    private String normalizeUsername(String username) {
        return username.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 构建拼图挑战缓存键。
     *
     * @param captchaId 挑战 ID
     * @return Redis Key
     */
    private String challengeKey(String captchaId) {
        return CHALLENGE_KEY_PREFIX + TenantConstants.DEFAULT_TENANT + ":" + captchaId;
    }

    /**
     * 构建一次性登录票据缓存键。
     *
     * @param captchaToken 票据 ID
     * @return Redis Key
     */
    private String tokenKey(String captchaToken) {
        return TOKEN_KEY_PREFIX + TenantConstants.DEFAULT_TENANT + ":" + captchaToken;
    }

    /**
     * 构建获取挑战频控缓存键。
     *
     * @param ip 客户端 IP
     * @return Redis Key
     */
    private String rateKey(String ip) {
        return RATE_KEY_PREFIX + TenantConstants.DEFAULT_TENANT + ":" + ip;
    }

    /**
     * 构建按来源 IP 统计登录失败次数的缓存键。
     *
     * @param ip 客户端 IP
     * @return Redis Key
     */
    private String failIpKey(String ip) {
        return FAIL_IP_KEY_PREFIX + TenantConstants.DEFAULT_TENANT + ":" + ip;
    }

    /**
     * 构建按账号统计登录失败次数的缓存键。
     *
     * @param normalizedUsername 归一化用户名
     * @return Redis Key
     */
    private String failUserKey(String normalizedUsername) {
        return FAIL_USER_KEY_PREFIX + TenantConstants.DEFAULT_TENANT + ":" + normalizedUsername;
    }
}
