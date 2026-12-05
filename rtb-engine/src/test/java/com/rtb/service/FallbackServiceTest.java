package com.rtb.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rtb.entity.Ad;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * M5 兜底广告单测：mock Redis，钉住回退链的每一级——
 * key 缺失 / 连接失败 / JSON 损坏 → 静态常量；合法 JSON → Redis 值优先。
 * 播种行为（SET NX）用运行时实验验证，不在单测覆盖（@PostConstruct 只有容器会调）。
 */
class FallbackServiceTest {

    private static final String STATIC_TITLE = "兜底保底广告";

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ValueOperations<String, String> ops = mockOps();
    private final FallbackService service =
            new FallbackService(redis, new ObjectMapper(), true, false);

    // 1. key 不存在（首次启动前 / 被人 DEL）→ 静态常量
    @Test
    void missingKeyFallsBackToStaticConstant() {
        when(ops.get(FallbackService.FALLBACK_KEY)).thenReturn(null);

        Ad ad = service.loadFallbackAd();

        assertEquals(STATIC_TITLE, ad.getTitle());
        assertEquals("fallback", ad.getCategoryCode());
    }

    // 2. Redis 不可用 → 静态常量：兜底路径不依赖故障依赖
    @Test
    void redisFailureFallsBackToStaticConstant() {
        when(ops.get(FallbackService.FALLBACK_KEY))
                .thenThrow(new RedisConnectionFailureException("redis down"));

        Ad ad = service.loadFallbackAd();

        assertEquals(STATIC_TITLE, ad.getTitle());
    }

    // 3. Redis 有合法 JSON → 解析结果优先（运营配置生效）
    @Test
    void validRedisJsonWinsOverStaticConstant() {
        when(ops.get(FallbackService.FALLBACK_KEY)).thenReturn("""
                {"id":9,"advertiserId":9,"title":"运营配置兜底","categoryCode":"fallback",
                 "bid":0.0,"dailyBudget":0.0,"status":1}
                """);

        Ad ad = service.loadFallbackAd();

        assertEquals("运营配置兜底", ad.getTitle());
        assertEquals(9L, ad.getId().longValue());
    }

    // 4. Redis 里是坏 JSON → 静态常量，解析异常不外泄
    @Test
    void malformedJsonFallsBackToStaticConstant() {
        when(ops.get(FallbackService.FALLBACK_KEY)).thenReturn("not-a-json");

        Ad ad = service.loadFallbackAd();

        assertEquals(STATIC_TITLE, ad.getTitle());
    }

    // 5. 每次返回新副本：调用方篡改一次，不影响后续请求
    @Test
    void returnedAdIsFreshCopy() {
        when(ops.get(FallbackService.FALLBACK_KEY)).thenReturn(null);

        Ad first = service.loadFallbackAd();
        Ad second = service.loadFallbackAd();
        assertNotSame(first, second);

        first.setTitle("被调用方篡改");
        assertEquals(STATIC_TITLE, service.loadFallbackAd().getTitle());
    }

    @SuppressWarnings("unchecked")
    private ValueOperations<String, String> mockOps() {
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        return valueOps;
    }
}
