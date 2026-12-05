package com.rtb.resilience;

import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * M5 最小熔断器：按依赖隔离，一个实例只包一个依赖（DB / Redis 各一个）。
 *
 * <pre>
 * CLOSED --连续失败>=threshold--> OPEN --冷却 cooldownMs--> HALF_OPEN --探针成功--> CLOSED
 *                                  ^                            |
 *                                  +----------探针失败-----------+
 * </pre>
 *
 * <p>三个关键取舍：
 * <ul>
 *   <li>{@link #enter()} 在 {@code call()} 的 try 之外执行：短路异常不能被 onFailure() 再记一次，
 *       否则 OPEN 期每个被挡下的请求都会刷新 openUntil，有流量时熔断永远恢复不了。</li>
 *   <li>只捕获 RuntimeException：Error（OOM 等）不是依赖故障，向上抛，不碰状态机。</li>
 *   <li>HALF_OPEN 只放一个探针：放一批等于把流量瞬间还给故障依赖，二次伤害。</li>
 * </ul>
 *
 * <p>时钟注入 {@link LongSupplier}（毫秒）：生产接 {@code System::currentTimeMillis}，
 * 单测接可拨动的假时钟，全程不需要 sleep。
 */
public class CircuitBreaker {

    public enum State { CLOSED, OPEN, HALF_OPEN }

    private final int failureThreshold;
    private final long cooldownMs;
    private final LongSupplier clock;

    private State state = State.CLOSED;
    private int failures = 0;          // 连续失败数，成功即清零
    private long openUntil = 0;        // OPEN 的冷却截止时刻（毫秒）
    private boolean probeInFlight = false;

    public CircuitBreaker(int failureThreshold, long cooldownMs, LongSupplier clock) {
        this.failureThreshold = failureThreshold;
        this.cooldownMs = cooldownMs;
        this.clock = clock;
    }

    public <T> T call(Supplier<T> action) {
        enter();                       // 短路判断：抛在 try 外，不会被下方 catch 重复计数
        try {
            T result = action.get();
            onSuccess();
            return result;
        } catch (RuntimeException e) {
            onFailure();
            throw e;                   // 原异常透传，保持调用方语义
        }
    }

    private synchronized void enter() {
        long now = clock.getAsLong();
        if (state == State.OPEN) {
            if (now < openUntil) {
                throw new BreakerOpenException();
            }
            state = State.HALF_OPEN;   // 冷却结束，进入半开
        }
        if (state == State.HALF_OPEN) {
            if (probeInFlight) {
                throw new BreakerOpenException();  // 已有探针在飞，其余一律短路
            }
            probeInFlight = true;
        }
    }

    private synchronized void onSuccess() {
        state = State.CLOSED;
        failures = 0;
        probeInFlight = false;
    }

    private synchronized void onFailure() {
        probeInFlight = false;
        if (state == State.HALF_OPEN) {
            open();                    // 探针失败：重新冷却
            return;
        }
        if (++failures >= failureThreshold) {
            open();
        }
    }

    private void open() {
        state = State.OPEN;
        openUntil = clock.getAsLong() + cooldownMs;
    }
}
