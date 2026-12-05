package com.rtb.resilience;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * M5 熔断器单测：不启 Spring 容器，用可拨动的假时钟替代真实等待。
 * 每条用例都只从外部行为观察状态机（是否执行、抛什么异常），不读私有字段。
 */
class CircuitBreakerTest {

    private static final int THRESHOLD = 5;
    private static final long COOLDOWN_MS = 5000;

    private final AtomicLong now = new AtomicLong(1_000_000L);
    private final CircuitBreaker breaker = new CircuitBreaker(THRESHOLD, COOLDOWN_MS, now::get);

    // 1. 连续失败到阈值开闸：第 6 次起短路，action 不再执行
    @Test
    void opensAfterThresholdConsecutiveFailures() {
        AtomicInteger executions = new AtomicInteger();
        Supplier<String> failing = () -> {
            executions.incrementAndGet();
            throw new IllegalStateException("boom");
        };

        for (int i = 0; i < THRESHOLD; i++) {
            assertThrows(IllegalStateException.class, () -> breaker.call(failing));
        }
        assertEquals(THRESHOLD, executions.get(), "阈值内的失败调用都应真的执行");

        assertThrows(BreakerOpenException.class, () -> breaker.call(failing));
        assertEquals(THRESHOLD, executions.get(), "OPEN 后不应再触达依赖");
    }

    // 2. 成功清零：4 败 + 1 成 + 4 败仍在阈值内，不开闸
    @Test
    void successResetsConsecutiveFailureCount() {
        failTimes(4);
        assertEquals("ok", breaker.call(() -> "ok"));
        failTimes(4);
        assertEquals("ok", breaker.call(() -> "ok"), "计数已清零，不应开闸");
    }

    // 3. 冷却结束后只放一个探针，其余调用在探针期间被短路
    @Test
    void halfOpenAllowsOnlyOneProbe() {
        tripBreaker();
        now.addAndGet(COOLDOWN_MS + 1);

        AtomicInteger probeExecutions = new AtomicInteger();
        AtomicInteger shortCircuits = new AtomicInteger();
        Supplier<String> probe = () -> {
            probeExecutions.incrementAndGet();
            try {
                breaker.call(() -> "intruder");
                fail("探针执行期间，第二个调用必须被短路");
            } catch (BreakerOpenException expected) {
                shortCircuits.incrementAndGet();
            }
            return "probe-ok";
        };

        assertEquals("probe-ok", breaker.call(probe));
        assertEquals(1, probeExecutions.get());
        assertEquals(1, shortCircuits.get());
    }

    // 4. 探针成功 -> CLOSED，且连续失败计数清零
    @Test
    void probeSuccessClosesBreakerAndResetsCounter() {
        tripBreaker();
        now.addAndGet(COOLDOWN_MS + 1);

        assertEquals("ok", breaker.call(() -> "ok"));
        failTimes(4);
        assertEquals("ok", breaker.call(() -> "ok"), "闭合后计数应从 0 重新累计");
    }

    // 5. 探针失败 -> 重新 OPEN，冷却从探针失败时刻重算
    @Test
    void probeFailureReopensWithFreshCooldown() {
        tripBreaker();
        now.addAndGet(COOLDOWN_MS + 1);      // 第一轮冷却结束

        assertThrows(IllegalStateException.class, () -> breaker.call(() -> {
            throw new IllegalStateException("probe failed");
        }));

        AtomicInteger executions = new AtomicInteger();
        Supplier<String> counting = () -> {
            executions.incrementAndGet();
            return "ok";
        };
        // 旧冷却期已过，但新 openUntil = 失败时刻 + cooldown，必须继续短路
        assertThrows(BreakerOpenException.class, () -> breaker.call(counting));
        assertEquals(0, executions.get());

        now.addAndGet(COOLDOWN_MS + 1);      // 新一轮冷却结束
        assertEquals("ok", breaker.call(counting));
        assertEquals(1, executions.get());
    }

    // 6. 依赖异常原样透传，不被包装
    @Test
    void dependencyExceptionPropagatesUnwrapped() {
        IllegalStateException original = new IllegalStateException("original");
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> breaker.call(() -> { throw original; }));
        assertSame(original, thrown);
    }

    /** 连续失败到开闸，并用一次短路确认状态 */
    private void tripBreaker() {
        failTimes(THRESHOLD);
        assertThrows(BreakerOpenException.class, () -> breaker.call(() -> "never"));
    }

    private void failTimes(int times) {
        for (int i = 0; i < times; i++) {
            assertThrows(IllegalStateException.class, () -> breaker.call(() -> {
                throw new IllegalStateException("boom");
            }));
        }
    }
}
