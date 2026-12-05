package com.rtb.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * M3：预算扣减的存储约定。
 *
 * <p>Redis 里金额一律存「分」(long)：{@code DECRBY/INCRBY} 只接受整数，
 * 二进制浮点也精确表示不了 0.1 这类十进制小数，累加会漂移。
 *
 * <p>key 按天分桶：跨天自动获得新预算；TTL 2 天让昨天的 key 自然过期。
 */
@Service
public class BudgetService {

    private static final DateTimeFormatter DAY_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final Duration KEY_TTL = Duration.ofDays(2);

    /**
     * 扣减脚本：读-判-写合成一次原子执行。结果只由 KEYS/ARGV 决定，
     * 不调用 TIME/RANDOMKEY、不读 Java 侧状态，保证可重放/复制一致。
     */
    private static final String DEDUCT_LUA = """
            local bal = redis.call('GET', KEYS[1])
            if not bal then
              redis.call('SET', KEYS[1], ARGV[2])
              redis.call('SET', KEYS[2], 0)
              redis.call('EXPIRE', KEYS[1], ARGV[3])
              redis.call('EXPIRE', KEYS[2], ARGV[3])
              bal = ARGV[2]
            end
            local amt = tonumber(ARGV[1])
            local remain = tonumber(bal)
            if remain < amt then
              return 0
            end
            redis.call('DECRBY', KEYS[1], amt)
            redis.call('INCRBY', KEYS[2], amt)
            return 1
            """;

    /** 内部走 EVALSHA，脚本变更后自动重新加载 */
    private static final RedisScript<Long> DEDUCT =
            new DefaultRedisScript<>(DEDUCT_LUA, Long.class);

    private final StringRedisTemplate redis;
    private final String mode;

    public BudgetService(StringRedisTemplate redis,
                         @Value("${rtb.budget.mode:naive}") String mode) {
        this.redis = redis;
        this.mode = mode.toLowerCase(Locale.ROOT);
        // 配错直接 fail-fast，避免实验时静默跑成另一种实现、污染结论
        if (!this.mode.equals("naive") && !this.mode.equals("lua")) {
            throw new IllegalArgumentException("rtb.budget.mode 只支持 naive | lua，实际: " + mode);
        }
    }

    String budgetKey(Long adId) {
        return "budget:" + adId + ":" + today();
    }

    String spentKey(Long adId) {
        return "spent:" + adId + ":" + today();
    }

    /** 元 -> 分；出现小数分直接抛异常，暴露上游 bug 而不是静默截断 */
    long toCents(BigDecimal amount) {
        return amount.movePointRight(2).longValueExact();
    }

    /**
     * 首次访问播种当日预算。必须 SET NX：已存在的 key 里是扣减后的余额，
     * 普通 SET 会把已消耗预算重置回满额。
     */
    public void initIfAbsent(Long adId, BigDecimal dailyBudget) {
        redis.opsForValue().setIfAbsent(budgetKey(adId), String.valueOf(toCents(dailyBudget)), KEY_TTL);
    }

    /** 按 rtb.budget.mode 分发：naive 用于实验对照，lua 是并发正确的实现 */
    public boolean deduct(Long adId, BigDecimal dailyBudget, BigDecimal amount) {
        return "lua".equals(mode)
                ? deductLua(adId, dailyBudget, amount)
                : deductNaive(adId, dailyBudget, amount);
    }

    /**
     * 朴素扣减：GET -> Java 比较 -> DECRBY，故意保留并发窗口（M3 实验 A 用）。
     *
     * <p>窗口在「比较」与「扣减」之间：两个请求同时读到同一余额、都判断够扣、
     * 都执行 DECRBY，就会超扣。这里不做任何修复，Lua 版才是正解。
     */
    public boolean deductNaive(Long adId, BigDecimal dailyBudget, BigDecimal amount) {
        String bKey = budgetKey(adId);
        String sKey = spentKey(adId);

        String bal = redis.opsForValue().get(bKey);          // ① 读
        if (bal == null) {
            redis.opsForValue().setIfAbsent(bKey, String.valueOf(toCents(dailyBudget)), KEY_TTL);
            bal = redis.opsForValue().get(bKey);
        }

        long amt = toCents(amount);
        if (bal == null || Long.parseLong(bal) < amt) {      // ② 比
            return false;
        }

        redis.opsForValue().decrement(bKey, amt);            // ③ 扣（窗口就在 ②③ 之间）
        redis.opsForValue().increment(sKey, amt);
        Long spentTtl = redis.getExpire(sKey);
        if (spentTtl != null && spentTtl < 0) {              // INCRBY 新建的 spent key 没有 TTL，补上
            redis.expire(sKey, KEY_TTL);
        }
        return true;
    }

    /**
     * Lua 原子扣减：GET/判断/DECRBY/INCRBY 在 Redis 服务端一次执行完，
     * 期间不会被其他命令打断，②③ 之间的窗口消失；还只有一次网络往返。
     */
    public boolean deductLua(Long adId, BigDecimal dailyBudget, BigDecimal amount) {
        Long r = redis.execute(DEDUCT,
                List.of(budgetKey(adId), spentKey(adId)),
                String.valueOf(toCents(amount)),
                String.valueOf(toCents(dailyBudget)),
                String.valueOf(KEY_TTL.toSeconds()));
        return r != null && r == 1L;
    }

    private static String today() {
        return LocalDate.now().format(DAY_FMT);
    }
}
