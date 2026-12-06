package com.rtb.service;

import com.rtb.entity.Ad;
import com.rtb.mapper.AdMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * M9 优化 B：候选检索的热点组合本地缓存。
 *
 * <p>键 = region|ageBucket|gender|category，与 SQL 过滤条件一一对应；
 * 请求原始 age 不进键——分桶后才决定结果集。
 *
 * <p>TTL 必须很短（默认 2s）：新广告、下架、改出价最多延迟一个 TTL 可见。
 * 缓存只解决「读多写少 + 重复组合」，真实流量越分散命中率越低。
 *
 * <p>只缓存检索结果，不缓存预算：预算扣减必须每请求原子执行（M3 语义），
 * 绕过即超扣。
 *
 * <p>rtb.cache.enabled=false 时直通 DB，用于 A/B 对照；命中/未命中计数经
 * Micrometer 暴露在 /actuator/metrics/rtb.cache.hits、rtb.cache.misses。
 */
@Service
public class CandidateCacheService {

    private static final Logger log = LoggerFactory.getLogger(CandidateCacheService.class);

    private final AdMapper adMapper;
    private final int limit;
    private final boolean enabled;
    private final long ttlNanos;
    private final Counter hits;
    private final Counter misses;
    /** 组合数上限 = 地域×年龄×性别×类目，容量有界；过期条目在读取时失效 */
    private final ConcurrentHashMap<String, Entry> cache = new ConcurrentHashMap<>();

    public CandidateCacheService(AdMapper adMapper,
                                 MeterRegistry meterRegistry,
                                 @Value("${rtb.query.limit:50}") int limit,
                                 @Value("${rtb.cache.enabled:false}") boolean enabled,
                                 @Value("${rtb.cache.ttl-ms:2000}") long ttlMs) {
        this.adMapper = adMapper;
        this.limit = limit;
        this.enabled = enabled;
        this.ttlNanos = ttlMs * 1_000_000L;
        this.hits = Counter.builder("rtb.cache.hits").description("候选缓存命中次数").register(meterRegistry);
        this.misses = Counter.builder("rtb.cache.misses").description("候选缓存未命中次数").register(meterRegistry);
        log.info("候选缓存: enabled={}, ttl={}ms, queryLimit={}", enabled, ttlMs, limit);
    }

    public List<Ad> findCandidates(String region, String ageBucket,
                                   String gender, String categoryCode) {
        if (!enabled) {
            return adMapper.findCandidates(region, ageBucket, gender, categoryCode, limit);
        }
        String key = region + '|' + ageBucket + '|' + gender + '|' + categoryCode;
        long now = System.nanoTime();
        Entry entry = cache.get(key);
        if (entry != null && entry.expiresAtNanos > now) {
            hits.increment();
            return entry.candidates;
        }
        misses.increment();
        List<Ad> candidates = List.copyOf(
                adMapper.findCandidates(region, ageBucket, gender, categoryCode, limit));
        cache.put(key, new Entry(candidates, now + ttlNanos));
        return candidates;
    }

    private record Entry(List<Ad> candidates, long expiresAtNanos) {
    }
}
