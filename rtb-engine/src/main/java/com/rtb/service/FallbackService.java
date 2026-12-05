package com.rtb.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rtb.entity.Ad;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;

/**
 * M5 兜底广告：所有失败出口的最后收敛点。
 *
 * <p>来源优先级：Redis {@code fallback:ad}（运营可改、无需发版）→ 进程内静态常量
 * （Redis 不可用时的最后保底）。兜底路径本身绝不能再依赖故障依赖。
 */
@Service
public class FallbackService {

    private static final Logger log = LoggerFactory.getLogger(FallbackService.class);

    /** 不加 TTL：兜底 key 一旦过期兜底就断了，取向与 budget:* 按天过期相反 */
    static final String FALLBACK_KEY = "fallback:ad";

    private static final Ad STATIC_FALLBACK = buildStatic();

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final boolean enabled;
    private final boolean force;

    public FallbackService(StringRedisTemplate redis,
                           ObjectMapper objectMapper,
                           @Value("${rtb.fallback.enabled:true}") boolean enabled,
                           @Value("${rtb.fallback.force:false}") boolean force) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.enabled = enabled;
        this.force = force;
    }

    /**
     * 启动时播种：SET NX，key 已存在则不覆盖（可能被运营人工改过）。
     * best-effort：失败只记 warn —— Redis 挂着时应用仍必须能启动、能走静态兜底。
     */
    @PostConstruct
    void seedFallbackAd() {
        try {
            String json = objectMapper.writeValueAsString(STATIC_FALLBACK);
            Boolean created = redis.opsForValue().setIfAbsent(FALLBACK_KEY, json);
            log.info("兜底广告播种{}", Boolean.TRUE.equals(created) ? "完成" : "跳过（已存在，不覆盖）");
        } catch (Exception e) {
            log.warn("兜底广告播种失败（不影响启动，后续走静态常量）: {}", e.toString());
        }
    }

    /**
     * 兜底广告获取：Redis 优先，任何失败都落到静态常量。
     *
     * <p>catch 必须宽：连接失败是 RuntimeException，JSON 解析失败是受检异常，
     * 两类都要兜住 —— 兜底路径自己再抛异常，M5 就没有兜底可言。
     * 每次返回新副本，避免调用方修改共享实例污染后续请求。
     */
    public Ad loadFallbackAd() {
        try {
            String json = redis.opsForValue().get(FALLBACK_KEY);
            if (json != null) {
                return objectMapper.readValue(json, Ad.class);
            }
        } catch (Exception e) {
            log.warn("读取 Redis 兜底广告失败，回退静态常量: {}", e.toString());
        }
        return copyOf(STATIC_FALLBACK);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean isForce() {
        return force;
    }

    private static Ad buildStatic() {
        Ad ad = new Ad();
        ad.setId(0L);
        ad.setAdvertiserId(0);
        ad.setTitle("兜底保底广告");
        ad.setCategoryCode("fallback");
        ad.setBid(BigDecimal.ZERO);
        ad.setDailyBudget(BigDecimal.ZERO);
        ad.setStatus(1);
        return ad;
    }

    private static Ad copyOf(Ad src) {
        Ad ad = new Ad();
        ad.setId(src.getId());
        ad.setAdvertiserId(src.getAdvertiserId());
        ad.setTitle(src.getTitle());
        ad.setCategoryCode(src.getCategoryCode());
        ad.setBid(src.getBid());
        ad.setDailyBudget(src.getDailyBudget());
        ad.setStatus(src.getStatus());
        return ad;
    }
}
