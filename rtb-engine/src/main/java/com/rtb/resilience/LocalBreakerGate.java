package com.rtb.resilience;

import java.util.function.Supplier;

/**
 * M5 自写熔断器的适配层（impl=local），保留为 A/B 基线。
 *
 * <p>必须真正委托给 {@link CircuitBreaker}，不能顺手重写一套：
 * 基线一旦语义漂移，sentinel 的对比数据就失去参照意义。
 */
public class LocalBreakerGate implements BreakerGate {

    private final CircuitBreaker breaker;

    public LocalBreakerGate(CircuitBreaker breaker) {
        this.breaker = breaker;
    }

    @Override
    public <T> T call(Supplier<T> action) {
        return breaker.call(action);
    }

    @Override
    public String impl() {
        return "local";
    }
}
