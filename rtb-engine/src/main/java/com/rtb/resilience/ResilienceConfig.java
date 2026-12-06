package com.rtb.resilience;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * M5/M8 熔断器装配：按依赖隔离，DB / Redis 各一个单例。
 *
 * <p>必须是单例：熔断状态（local 的 failures/openUntil，sentinel 的统计窗口）活在实例里，
 * 若每次请求 new 一个，计数每次从零开始，熔断永远不会跳闸。
 *
 * <p>M8 起按 rtb.circuit-breaker.impl 切换实现：
 * local = M5 自写熔断器（A/B 基线），sentinel = 阿里 Sentinel 慢调用比例熔断（默认）。
 * 业务代码只依赖 BreakerGate，两种模式切换不改一行调用。
 *
 * <p>时钟接 System::currentTimeMillis（冷却是人尺度时长）；
 * 整链 deadline 才用 System.nanoTime（单调，不受校时影响），两者别混。
 */
@Configuration
public class ResilienceConfig {

    @Value("${rtb.circuit-breaker.impl:sentinel}")
    private String impl;

    @Bean
    public BreakerGate dbBreaker(
            @Value("${rtb.circuit-breaker.failure-threshold:5}") int failureThreshold,
            @Value("${rtb.circuit-breaker.cooldown-ms:5000}") long cooldownMs) {
        return newGate(SentinelResources.DB_CANDIDATES, failureThreshold, cooldownMs);
    }

    @Bean
    public BreakerGate redisBreaker(
            @Value("${rtb.circuit-breaker.failure-threshold:5}") int failureThreshold,
            @Value("${rtb.circuit-breaker.cooldown-ms:5000}") long cooldownMs) {
        return newGate(SentinelResources.REDIS_BUDGET, failureThreshold, cooldownMs);
    }

    private BreakerGate newGate(String resource, int failureThreshold, long cooldownMs) {
        return "local".equals(impl)
                ? new LocalBreakerGate(new CircuitBreaker(failureThreshold, cooldownMs, System::currentTimeMillis))
                : new SentinelBreakerGate(resource);
    }
}
