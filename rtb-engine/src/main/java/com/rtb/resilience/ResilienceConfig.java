package com.rtb.resilience;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * M5 熔断器装配：按依赖隔离，DB / Redis 各一个单例。
 *
 * <p>必须是单例：状态（failures / openUntil / probeInFlight）活在实例里，
 * 若每次请求 new 一个，计数每次从零开始，熔断永远不会跳闸。
 *
 * <p>时钟接 System::currentTimeMillis（冷却是人尺度时长）；
 * 整链 deadline 才用 System.nanoTime（单调，不受校时影响），两者别混。
 */
@Configuration
public class ResilienceConfig {

    @Bean
    public CircuitBreaker dbBreaker(
            @Value("${rtb.circuit-breaker.failure-threshold:5}") int failureThreshold,
            @Value("${rtb.circuit-breaker.cooldown-ms:5000}") long cooldownMs) {
        return new CircuitBreaker(failureThreshold, cooldownMs, System::currentTimeMillis);
    }

    @Bean
    public CircuitBreaker redisBreaker(
            @Value("${rtb.circuit-breaker.failure-threshold:5}") int failureThreshold,
            @Value("${rtb.circuit-breaker.cooldown-ms:5000}") long cooldownMs) {
        return new CircuitBreaker(failureThreshold, cooldownMs, System::currentTimeMillis);
    }
}
