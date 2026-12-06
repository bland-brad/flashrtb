package com.rtb.resilience;

import java.util.function.Supplier;

/**
 * M8 熔断闸门抽象：把「放行 → 执行 → 结果回报」收敛成一次 call()。
 *
 * <p>BidService 里有两处受保护调用（候选检索、预算扣减），自写版要手写三步，
 * Sentinel 版是 entry/exit + trace；抽成接口后调用方不会漏写 exit / 漏报失败，
 * 且 impl=local|sentinel 一键切换，业务代码零改动。
 *
 * <p>约定：action 内抛出的 RuntimeException 原样透传；
 * 未放行（熔断/限流）统一抛 {@link BreakerOpenException}，与下游失败区分开。
 */
public interface BreakerGate {

    <T> T call(Supplier<T> action);

    /** 启动日志/观测用：当前闸门的实现标识 */
    String impl();
}
