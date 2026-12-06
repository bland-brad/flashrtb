package com.rtb.resilience;

import com.alibaba.csp.sentinel.Entry;
import com.alibaba.csp.sentinel.SphU;
import com.alibaba.csp.sentinel.Tracer;
import com.alibaba.csp.sentinel.slots.block.BlockException;

import java.util.function.Supplier;

/**
 * Sentinel 闸门（impl=sentinel）：entry → action → exit 圈出的墙钟时间就是 RT 统计口径。
 *
 * <p>三个关键点：
 * <ul>
 *   <li>{@link BlockException} 表示「未放行」（熔断/限流），本次没有触达下游，
 *       不是一次新的失败；转成 {@link BreakerOpenException} 让调用方走兜底，
 *       绝不能计入熔断统计，否则冷却期永远走不完。</li>
 *   <li>{@code Tracer.traceEntry} 把 action 内异常显式计入 error 统计，
 *       为将来切「异常比例 / 异常数」规则留埋点（慢调用比例不需要它）。</li>
 *   <li>{@code entry.exit()} 只在获取成功后调用（entry 非空），否则 NPE；
 *       exit 在 finally 里执行，保证 RT 统计不被异常路径漏掉。</li>
 * </ul>
 */
public class SentinelBreakerGate implements BreakerGate {

    private final String resource;

    public SentinelBreakerGate(String resource) {
        this.resource = resource;
    }

    @Override
    public <T> T call(Supplier<T> action) {
        Entry entry = null;
        try {
            entry = SphU.entry(resource);          // 未放行 → BlockException
            try {
                return action.get();
            } catch (RuntimeException e) {
                Tracer.traceEntry(e, entry);       // 为异常比例 / 异常数规则留埋点
                throw e;
            }
        } catch (BlockException be) {
            // 短路：未触达下游，不能计入失败
            throw new BreakerOpenException();
        } finally {
            if (entry != null) {
                entry.exit();                      // RT 统计在此结算
            }
        }
    }

    @Override
    public String impl() {
        return "sentinel(resource=" + resource + ")";
    }
}
