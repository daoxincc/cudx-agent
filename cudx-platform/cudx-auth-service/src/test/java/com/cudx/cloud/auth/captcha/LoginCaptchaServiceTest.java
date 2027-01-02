package com.cudx.cloud.auth.captcha;

import com.cudx.cloud.auth.captcha.LoginCaptchaService.CaptchaChallengeResponse;
import com.cudx.cloud.auth.captcha.LoginCaptchaService.CaptchaPolicyResponse;
import com.cudx.cloud.auth.captcha.LoginCaptchaService.CaptchaVerifyRequest;
import com.cudx.cloud.auth.captcha.LoginCaptchaService.CaptchaVerifyResponse;
import com.cudx.cloud.auth.captcha.LoginCaptchaService.TrailPoint;
import com.cudx.cloud.auth.config.AuthCaptchaProperties;
import com.cudx.cloud.auth.entity.OAuth2RegisteredClientEntity;
import com.cudx.cloud.auth.enums.AuthErrorCode;
import com.cudx.cloud.auth.enums.LoginCaptchaMode;
import com.cudx.cloud.auth.mapper.OAuth2RegisteredClientMapper;
import com.cudx.cloud.common.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * {@link LoginCaptchaService} 与 {@link SliderCaptchaGenerator} 单元测试。
 */
@ExtendWith(MockitoExtension.class)
class LoginCaptchaServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOps;

    @Mock
    private OAuth2RegisteredClientMapper clientMapper;

    private SliderCaptchaGenerator generator;
    private AuthCaptchaProperties properties;
    private LoginCaptchaService service;
    private Map<String, String> store;

    @BeforeEach
    void setUp() {
        generator = new SliderCaptchaGenerator();
        properties = new AuthCaptchaProperties();
        properties.setDefaultMode(LoginCaptchaMode.ALWAYS);
        properties.setDefaultFailThreshold(3);
        properties.setTolerancePx(6);
        properties.setRateLimitPerMinute(10);
        store = new ConcurrentHashMap<>();

        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
        lenient().doAnswer(inv -> {
            String key = inv.getArgument(0);
            String val = inv.getArgument(1);
            store.put(key, val);
            return null;
        }).when(valueOps).set(anyString(), anyString(), any(Duration.class));
        lenient().when(valueOps.get(anyString())).thenAnswer(inv -> store.get(inv.<String>getArgument(0)));
        lenient().when(valueOps.getAndDelete(anyString())).thenAnswer(inv -> store.remove(inv.<String>getArgument(0)));
        lenient().when(valueOps.increment(anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            long next = Long.parseLong(store.getOrDefault(key, "0")) + 1L;
            store.put(key, Long.toString(next));
            return next;
        });
        lenient().when(redisTemplate.expire(anyString(), any(Duration.class))).thenReturn(true);
        lenient().when(redisTemplate.delete(anyString())).thenAnswer(inv -> store.remove(inv.<String>getArgument(0)) != null);

        service = new LoginCaptchaService(generator, redisTemplate, properties, clientMapper, "cudx-web");
    }

    @Test
    void generatorProducesValidPngDataUris() {
        SliderCaptchaGenerator.GeneratedPuzzle puzzle = generator.generate();
        assertTrue(puzzle.backgroundImage().startsWith("data:image/png;base64,"));
        assertTrue(puzzle.sliderImage().startsWith("data:image/png;base64,"));
        assertEquals(SliderCaptchaGenerator.CANVAS_WIDTH, puzzle.canvasWidth());
        assertEquals(SliderCaptchaGenerator.CANVAS_HEIGHT, puzzle.canvasHeight());
        assertTrue(puzzle.targetX() >= 96 && puzzle.targetX() < puzzle.canvasWidth());
        assertTrue(puzzle.sliderY() >= 18 && puzzle.sliderY() < puzzle.canvasHeight());
    }

    @Test
    void challengeVerifyAndConsumeTokenOnce() {
        CaptchaChallengeResponse challenge = service.createChallenge("127.0.0.1");
        assertNotNull(challenge.captchaId());
        String stored = store.get("cudx:auth:captcha:challenge:default:" + challenge.captchaId());
        assertNotNull(stored);
        int expectedX = Integer.parseInt(stored.split("\\|")[0]);

        List<TrailPoint> trail = List.of(
                new TrailPoint(0, 0, 0),
                new TrailPoint(expectedX / 2, 2, 240),
                new TrailPoint(expectedX, 1, 520)
        );
        CaptchaVerifyResponse verified = service.verifyChallenge(
                new CaptchaVerifyRequest(challenge.captchaId(), expectedX + 2, 520L, trail),
                "127.0.0.1"
        );
        assertNotNull(verified.captchaToken());

        // 首次消费成功
        assertDoesNotThrow(() -> service.requireAndConsumeTokenIfNeeded("admin", verified.captchaToken(), "127.0.0.1"));

        // 二次复用同一票据必须失败
        BusinessException replay = assertThrows(BusinessException.class,
                () -> service.requireAndConsumeTokenIfNeeded("admin", verified.captchaToken(), "127.0.0.1"));
        assertEquals(AuthErrorCode.CAPTCHA_INVALID_OR_EXPIRED.messageCode(), replay.getMessageCode());
    }

    @Test
    void verifyFailsWhenOffsetExceedsToleranceOrDurationTooShort() {
        CaptchaChallengeResponse first = service.createChallenge("10.0.0.1");
        int expectedX = Integer.parseInt(store.get("cudx:auth:captcha:challenge:default:" + first.captchaId()).split("\\|")[0]);
        List<TrailPoint> trail = List.of(
                new TrailPoint(0, 0, 0),
                new TrailPoint(expectedX / 2, 1, 200),
                new TrailPoint(expectedX + 20, 0, 450)
        );
        BusinessException badOffset = assertThrows(BusinessException.class, () -> service.verifyChallenge(
                new CaptchaVerifyRequest(first.captchaId(), expectedX + 20, 450L, trail), "10.0.0.1"));
        assertEquals(AuthErrorCode.CAPTCHA_INVALID_OR_EXPIRED.messageCode(), badOffset.getMessageCode());

        // 耗时过短（疑似脚本直传）被拒
        CaptchaChallengeResponse second = service.createChallenge("10.0.0.1");
        int expectedX2 = Integer.parseInt(store.get("cudx:auth:captcha:challenge:default:" + second.captchaId()).split("\\|")[0]);
        List<TrailPoint> fastTrail = List.of(
                new TrailPoint(0, 0, 0),
                new TrailPoint(expectedX2 / 2, 0, 10),
                new TrailPoint(expectedX2, 0, 20)
        );
        BusinessException tooFast = assertThrows(BusinessException.class, () -> service.verifyChallenge(
                new CaptchaVerifyRequest(second.captchaId(), expectedX2, 20L, fastTrail), "10.0.0.1"));
        assertEquals(AuthErrorCode.CAPTCHA_INVALID_OR_EXPIRED.messageCode(), tooFast.getMessageCode());
    }

    @Test
    void rateLimitBlocksExcessiveChallengeRequests() {
        properties.setRateLimitPerMinute(5);
        for (int i = 0; i < 5; i++) {
            service.createChallenge("192.168.1.9");
        }
        BusinessException limited = assertThrows(BusinessException.class, () -> service.createChallenge("192.168.1.9"));
        assertEquals(AuthErrorCode.CAPTCHA_RATE_LIMITED.messageCode(), limited.getMessageCode());
    }

    @Test
    void adaptivePolicyTriggersAfterFailureThresholdAndDisabledSkips() {
        OAuth2RegisteredClientEntity adaptiveClient = new OAuth2RegisteredClientEntity();
        adaptiveClient.setLoginCaptchaMode(LoginCaptchaMode.ADAPTIVE.name());
        adaptiveClient.setLoginCaptchaFailThreshold(2);
        when(clientMapper.selectOne(any())).thenReturn(adaptiveClient);

        CaptchaPolicyResponse before = service.getPolicy("alice", "10.0.0.2");
        assertEquals("ADAPTIVE", before.mode());
        assertFalse(before.required());

        service.recordLoginFailure("alice", "10.0.0.2");
        service.recordLoginFailure("alice", "10.0.0.2");

        CaptchaPolicyResponse after = service.getPolicy("alice", "10.0.0.2");
        assertTrue(after.required());

        BusinessException requiredEx = assertThrows(BusinessException.class,
                () -> service.requireAndConsumeTokenIfNeeded("alice", null, "10.0.0.2"));
        assertEquals(AuthErrorCode.CAPTCHA_REQUIRED.messageCode(), requiredEx.getMessageCode());

        // 后台切换为 DISABLED 后立即免验
        OAuth2RegisteredClientEntity disabledClient = new OAuth2RegisteredClientEntity();
        disabledClient.setLoginCaptchaMode(LoginCaptchaMode.DISABLED.name());
        disabledClient.setLoginCaptchaFailThreshold(3);
        when(clientMapper.selectOne(any())).thenReturn(disabledClient);

        assertFalse(service.getPolicy("alice", "10.0.0.2").required());
        assertDoesNotThrow(() -> service.requireAndConsumeTokenIfNeeded("alice", null, "10.0.0.2"));
    }

    @Test
    void failClosedWhenRedisUnavailable() {
        when(valueOps.increment(anyString())).thenThrow(new RedisConnectionFailureException("down"));
        BusinessException ex = assertThrows(BusinessException.class, () -> service.createChallenge("10.0.0.3"));
        assertEquals(AuthErrorCode.CAPTCHA_SERVICE_UNAVAILABLE.messageCode(), ex.getMessageCode());
    }
}
