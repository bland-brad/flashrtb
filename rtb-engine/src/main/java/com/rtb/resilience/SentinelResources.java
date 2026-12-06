package com.rtb.resilience;

/**
 * Sentinel 资源名：与依赖一一对应。
 *
 * <p>规则装载（SentinelRuleConfig）与闸门（SentinelBreakerGate）必须引用同一常量，
 * 字符串写错不会报错，只会静默地「规则不生效」——这是最难排查的一类配置故障。
 */
public final class SentinelResources {

    public static final String DB_CANDIDATES = "db:candidates";
    public static final String REDIS_BUDGET = "redis:budget";

    private SentinelResources() {
    }
}
