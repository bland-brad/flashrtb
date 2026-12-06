# M8 教程 · Sentinel 熔断替换

> 对应任务卡：M8 ｜ 建议用时：3-5 小时
> 验收核心：同一套故障演练下，Sentinel 与自写熔断器的开闸/短路/自愈行为对比有数据、有解释。

## 0. 这一关在解决什么

M5 的自写熔断器解决了「依赖故障时别继续撞墙」，但它是**连续失败计数**模型：

- 依赖"慢但没报错"时看不见（比如 RT 打满 800ms 但最终成功）；
- 阈值/冷却/半开逻辑全靠自己维护，边界容易写错。

M8 换成阿里 Sentinel 的**慢调用比例**熔断：

- 直接按 RT 判定「慢」——语义天然对齐 DB/Redis 变慢的故障形态；
- 状态机、统计窗口、探活交给框架；
- 自写实现保留为 `local` 模式，做 A/B 基线。

## 1. 先修概念

### 1.1 熔断策略必须匹配故障形态

| 策略 | 触发条件 | 适合的故障 |
|---|---|---|
| 慢调用比例（本项目） | 统计窗口内 RT > 阈值的请求占比超限 | DB 慢查询、连接池耗尽、下游变慢 |
| 异常比例 / 异常数 | 异常占比/数量超限 | 快速失败（连接拒绝、RST、5xx） |

**本项目两种故障都真实存在**：停 MySQL = 慢调用（~1s 超时），停 Redis = fast-fail（RST ~5ms）。所以 M8 会暴露一个关键结论：**慢调用比例对 Redis 的快速失败完全无感**——这不是 Sentinel 的 bug，是策略选错了。

### 1.2 Sentinel 核心对象

- **Resource**：被保护的逻辑单元，本项目两个：`db:candidates`、`redis:budget`；
- **Entry**：`SphU.entry(resource)` 获取，`entry.exit()` 释放；**RT 就是从 entry 到 exit 的墙钟时间**；
- **BlockException**：未放行（熔断/限流）时抛出，是「短路信号」，不是下游失败；
- **DegradeRule**：熔断规则（慢调用比例/异常比例/异常数），`DegradeRuleManager.loadRules()` 装载；
- **Tracer.traceEntry(e, entry)**：把 entry 块内抛出的异常显式计入 error 统计——为将来切「异常比例」规则备用。

### 1.3 规则字段的两个单位坑

- `count`：慢调用判定阈值，**毫秒**；
- `timeWindow`：熔断持续时长，**秒**（配置里是 ms，装载时 ÷1000，最小 1）。

### 1.4 为什么要 BreakerGate 抽象

`BidService` 里有两次「放行 → 执行 → 结果回报」：候选检索、单次扣减。自写版是三步手写，Sentinel 版是 entry/exit + trace。抽成 `BreakerGate.call(action)` 后：

- 调用方不可能漏写 exit / 漏报失败；
- `impl=local|sentinel` 一键切换，A/B 对照不改业务代码。

## 2. 实现步骤

### Step 0 依赖

```xml
<dependency>
  <groupId>com.alibaba.csp</groupId>
  <artifactId>sentinel-core</artifactId>
  <version>1.8.6</version>
</dependency>
```

只此一个：不引 dashboard / transport / AspectJ，规则全在代码里。

### Step 1 抽象与资源名

```java
public interface BreakerGate {
    <T> T call(Supplier<T> action);   // action 的异常按 RuntimeException 透传
    String impl();                    // 启动日志/观测用
}

public final class SentinelResources {
    public static final String DB_CANDIDATES = "db:candidates";
    public static final String REDIS_BUDGET = "redis:budget";
    private SentinelResources() {}
}
```

### Step 2 LocalBreakerGate（保留基线）

```java
public class LocalBreakerGate implements BreakerGate {
    private final CircuitBreaker breaker;
    public LocalBreakerGate(CircuitBreaker breaker) { this.breaker = breaker; }
    @Override public <T> T call(Supplier<T> action) { return breaker.call(action); }
    @Override public String impl() { return "local"; }
}
```

### Step 3 SentinelBreakerGate（核心）

```java
public class SentinelBreakerGate implements BreakerGate {

    private final String resource;

    public SentinelBreakerGate(String resource) { this.resource = resource; }

    @Override
    public <T> T call(Supplier<T> action) {
        Entry entry = null;
        try {
            entry = SphU.entry(resource);          // 未放行 → BlockException
            try {
                return action.get();
            } catch (RuntimeException e) {
                Tracer.traceEntry(e, entry);       // 为异常比例规则留埋点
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
    public String impl() { return "sentinel(resource=" + resource + ")"; }
}
```

### Step 4 规则装载

```java
@Configuration
@ConditionalOnProperty(name = "rtb.circuit-breaker.impl", havingValue = "sentinel", matchIfMissing = true)
public class SentinelRuleConfig {

    @Value("${rtb.circuit-breaker.slow-ratio:0.5}")   private double slowRatio;
    @Value("${rtb.circuit-breaker.db-slow-rt-ms:800}")  private double dbSlowRtMs;
    @Value("${rtb.circuit-breaker.redis-slow-rt-ms:100}") private double redisSlowRtMs;
    @Value("${rtb.circuit-breaker.min-request-amount:5}") private int minRequestAmount;
    @Value("${rtb.circuit-breaker.stat-interval-ms:1000}") private int statIntervalMs;
    @Value("${rtb.circuit-breaker.cooldown-ms:5000}") private long cooldownMs;

    @PostConstruct
    public void loadRules() {
        int timeWindowSec = (int) Math.max(1, cooldownMs / 1000);
        List<DegradeRule> rules = List.of(
                slowCallRule(SentinelResources.DB_CANDIDATES, dbSlowRtMs, timeWindowSec),
                slowCallRule(SentinelResources.REDIS_BUDGET, redisSlowRtMs, timeWindowSec));
        DegradeRuleManager.loadRules(rules);   // 覆盖式：全进程只在这里装载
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
```

### Step 5 装配切换

```java
@Configuration
public class ResilienceConfig {

    @Value("${rtb.circuit-breaker.impl:sentinel}")
    private String impl;

    @Bean(name = "dbBreaker")
    public BreakerGate dbBreaker(
            @Value("${rtb.circuit-breaker.failure-threshold:5}") int threshold,
            @Value("${rtb.circuit-breaker.cooldown-ms:5000}") long cooldownMs) {
        return "local".equals(impl)
                ? new LocalBreakerGate(new CircuitBreaker(threshold, cooldownMs, System::currentTimeMillis))
                : new SentinelBreakerGate(SentinelResources.DB_CANDIDATES);
    }

    @Bean(name = "redisBreaker")
    public BreakerGate redisBreaker(/* 同上 */) {
        return "local".equals(impl)
                ? new LocalBreakerGate(new CircuitBreaker(threshold, cooldownMs, System::currentTimeMillis))
                : new SentinelBreakerGate(SentinelResources.REDIS_BUDGET);
    }
}
```

### Step 6 BidService

注入类型从 `CircuitBreaker` 改为 `BreakerGate`，catch 顺序不变：

```java
try {
    candidates = dbBreaker.call(() -> adMapper.findCandidates(...));
} catch (BreakerOpenException e) {      // 必须在前
    return done(..., buildFallback(...));
} catch (RuntimeException e) {
    return done(..., buildFallback(...));
}
```

启动日志打印 `gate.impl()` 确认当前模式。

## 3. 实验手册

**实验 1 · 停 MySQL：local vs sentinel**

```bash
docker stop flashrtb-mysql
# 关键：并发！顺序请求 ~1s/个，1s 统计窗口内凑不满 minRequestAmount=5，
#      慢调用比例永远不触发。
seq 1 20 | xargs -P 10 -I{} curl -s -o /dev/null \
  -w 'status=%{http_code} time=%{time_total}s\n' \
  -X POST http://127.0.0.1:8080/bid -H 'Content-Type: application/json' \
  -d '{"slotCode":"slot-01","region":"110000","age":28,"gender":1,"categoryCode":"travel"}'
docker start flashrtb-mysql
```

记录：前几次 ~1.01s → 熔断打开后的毫秒级短路 → 冷却 5s 后探针 → 恢复 MySQL 后自愈时刻。
与 M5 local 基线（req1–5 ~1.01s、req6 起 4–5ms）对比，表格化。

**实验 2 · 停 Redis：观察策略错配**

```bash
docker stop flashrtb-redis
# 并发 10 发 20 个请求
docker start flashrtb-redis
```

预期：Redis RST fast-fail（~5ms）→ **慢调用比例永不触发** → 所有请求走「Redis 失败 → 兜底」；local 模式则连续 5 次失败后开闸。结论写清：快速失败型故障应换 `EXCEPTION_COUNT / EXCEPTION_RATIO` 策略。

**可选 2B**：给 `redis:budget` 加一条异常数规则（`grade=EXCEPTION_COUNT, count=5, minRequestAmount=5, statIntervalMs=1000, timeWindow=5`），重跑停 Redis → 应开闸。验证 `Tracer.traceEntry` 埋点生效。

**实验 3 · 隔离性**

停 MySQL 期间确认 `redis:budget` 资源未被熔断（预算扣减仍工作）；反之亦然。两个资源状态互不影响。

## 4. 常见坑

- **顺序请求测不出慢调用比例**：1s 窗口内凑不满最小请求数，必须并发。
- **timeWindow 单位是秒**：直接塞 5000 会变成 5000 秒。
- **count 是毫秒**：慢调用阈值别写成 0.8。
- **BlockException 计入失败**：冷却期永远走不完（短路不是失败）。
- **entry.exit() 在 entry 为空时调用**：NPE；只在获取成功后 exit。
- **规则装载分散**：`loadRules` 是覆盖式，多处调用会互相覆盖。
- **慢调用阈值设太低**：正常抖动就开闸（M5 曾实测 200ms 在并发下误开），DB 用 800ms 与 SQL hint 对齐。
- **异常规则不生效**：action 内异常没有 `Tracer.traceEntry`，error 统计永远是 0。
- **Redis 用慢调用比例**：fast-fail 看不出来——策略与故障形态要匹配。
- **local 适配层语义漂移**：`LocalBreakerGate` 必须真正委托给原 `CircuitBreaker`，不能重写一套。

## 5. 验收与复述

验收以任务卡清单为准（两场演练 + local 回归 + 隔离性）。复述三题：

1. 为什么选慢调用比例而不是异常比例？哪些故障形态它看不到（本项目里有实例）？
2. `SphU.entry()/exit()` 的 RT 边界在哪？`BlockException` 为什么不能算失败？
3. `timeWindow` 与 `statIntervalMs/minRequestAmount` 分别控制什么？和自写熔断「连续失败 5 次」的本质差异？
