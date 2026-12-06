package com.rtb.resilience;

import com.alibaba.csp.sentinel.slots.block.RuleConstant;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeRule;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeRuleManager;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * Sentinel 熔断规则装载（仅 impl=sentinel 时生效）。
 *
 * <p>本项目的故障形态两种都有（停 MySQL = ~1s 慢调用，停 Redis = ~5ms 快速失败），
 * 这里统一用「慢调用比例」：按 RT 判定，语义天然对齐 DB/Redis 变慢的形态；
 * 快速失败型故障（RST）它会完全无感，需改用异常数/异常比例规则——见教程实验 2。
 *
 * <p>两个单位坑：count 是毫秒（慢调用判定阈值），timeWindow 是秒（熔断持续时长），
 * 配置里的 cooldown-ms 换算时 ÷1000 且最小 1 秒。
 *
 * <p>loadRules 是覆盖式的：全进程只在这里装载，多处调用会互相覆盖。
 */
@Configuration
@ConditionalOnProperty(name = "rtb.circuit-breaker.impl", havingValue = "sentinel", matchIfMissing = true)
public class SentinelRuleConfig {

    private static final Logger log = LoggerFactory.getLogger(SentinelRuleConfig.class);

    @Value("${rtb.circuit-breaker.slow-ratio:0.5}")
    private double slowRatio;
    @Value("${rtb.circuit-breaker.db-slow-rt-ms:800}")
    private double dbSlowRtMs;
    @Value("${rtb.circuit-breaker.redis-slow-rt-ms:100}")
    private double redisSlowRtMs;
    @Value("${rtb.circuit-breaker.min-request-amount:5}")
    private int minRequestAmount;
    @Value("${rtb.circuit-breaker.stat-interval-ms:1000}")
    private int statIntervalMs;
    @Value("${rtb.circuit-breaker.cooldown-ms:5000}")
    private long cooldownMs;

    @PostConstruct
    public void loadRules() {
        int timeWindowSec = (int) Math.max(1, cooldownMs / 1000);
        List<DegradeRule> rules = List.of(
                slowCallRule(SentinelResources.DB_CANDIDATES, dbSlowRtMs, timeWindowSec),
                slowCallRule(SentinelResources.REDIS_BUDGET, redisSlowRtMs, timeWindowSec));
        DegradeRuleManager.loadRules(rules);
        log.info("Sentinel 规则已装载：DB {}ms / Redis {}ms，比例 {}，窗口 {}ms，熔断 {}s",
                dbSlowRtMs, redisSlowRtMs, slowRatio, statIntervalMs, timeWindowSec);
    }

    private DegradeRule slowCallRule(String resource, double slowRtMs, int timeWindowSec) {
        DegradeRule rule = new DegradeRule(resource);
        rule.setGrade(RuleConstant.DEGRADE_GRADE_RT);  // 1.8：慢调用比例
        rule.setCount(slowRtMs);                       // ms，不是秒
        rule.setSlowRatioThreshold(slowRatio);
        rule.setMinRequestAmount(minRequestAmount);
        rule.setStatIntervalMs(statIntervalMs);
        rule.setTimeWindow(timeWindowSec);             // 秒
        return rule;
    }
}
