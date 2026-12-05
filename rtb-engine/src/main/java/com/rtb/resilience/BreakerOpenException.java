package com.rtb.resilience;

/**
 * 熔断器短路异常：表示本次调用没有触达依赖（OPEN 期，或 HALF_OPEN 期探针已被别人占用）。
 *
 * <p>它必须与依赖自身的异常（超时、连接失败）区分开：
 * 短路不是一次新的失败，不能计入熔断统计。
 */
public class BreakerOpenException extends RuntimeException {

    public BreakerOpenException() {
        super("circuit breaker is open");
    }
}
