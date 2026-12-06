# M8 实验记录 · Sentinel 熔断替换

> 日期：2026-12-06 ｜ 模式：`rtb.circuit-breaker.impl=sentinel`（默认）与 `local`（M5 基线）
> 环境：JDK 17 / sentinel-core 1.8.6 / 三容器 healthy / 应用 8080 实测后已停止
> 构建：`mvn -q -DskipTests package` 通过（测试源编译通过，未执行用例）
> 本轮为 AI 代跑（用户点名「按教程把 M8 做了」），数据与日志均来自实测；复述题留用户口头回答。

## 0. 实现落点与启动确认

新增：`BreakerGate`（抽象）、`SentinelResources`（`db:candidates` / `redis:budget`）、
`LocalBreakerGate`（委托 M5 `CircuitBreaker`）、`SentinelBreakerGate`（entry/exit + `Tracer.traceEntry` + `BlockException → BreakerOpenException`）、
`SentinelRuleConfig`（`impl=sentinel` 时装载两条慢调用比例规则）。
修改：`ResilienceConfig`（按 `impl` 返回 Gate）、`BidService`（注入 `BreakerGate`、启动日志）、`pom.xml`（仅 sentinel-core）、`application.yml`。

实测启动日志（两行都是预期形态）：

```
BidService        : 熔断实现: db=sentinel(resource=db:candidates), redis=sentinel(resource=redis:budget)
SentinelRuleConfig: Sentinel 规则已装载：DB 800.0ms / Redis 100.0ms，比例 0.5，窗口 1000ms，熔断 5s
```

local 模式对照启动日志：`熔断实现: db=local, redis=local`（无 Sentinel 规则装载行，`@ConditionalOnProperty` 生效）。

规则：`slow-ratio=0.5`、`minRequestAmount=5`、`statIntervalMs=1000`、`timeWindow=5s`；
DB 慢调用阈值 800ms（与 SQL hint 对齐），Redis 100ms。

## 1. 实验 1 · 停 MySQL：sentinel vs local

请求均为标准 body（age=28 / travel，候选 5 条，基线 winner=ad6、payPrice=0.75）。

### 1.1 sentinel 模式

| 阶段 | 实测 |
|---|---|
| 停库 | 12:40:49.86 `docker stop flashrtb-mysql` |
| 并发突发（10 并发 × 20） | req1–10：1.008–1.023s；req11–20：0.006–0.023s（毫秒级短路） |
| 日志计数 | `DB 检索失败` 12 次（突发 10 + 两次探针），`DB 熔断短路` 20 次 |
| 冷却后探针（12:40:56.7，5 并发，库仍停） | 1 个放行 1.020s（打到下游失败）+ 4 个 8–10ms 短路 → **半开单探针，失败即重开** |
| 恢复 | 12:41:01.9 启动 MySQL；12:41:03 探针 1.012s 失败（库未就绪/连接池旧连接）→ 再等 5s；**12:41:09.3 自愈**（16.7ms，fallback=false），≈7.4s |

短路日志样本：

```
WARN ... BidService : DB 熔断短路，走兜底: com.rtb.resilience.BreakerOpenException: circuit breaker is open
```

### 1.2 local 模式（同一套演练）

| 阶段 | 实测 |
|---|---|
| 停库 | 12:41:40.22 |
| 并发突发（10 并发 × 20） | req1–10：1.013–1.021s；req11–20：0.002–0.007s |
| 日志计数（累计） | `DB 检索失败` 11，`DB 熔断短路` 18 |
| 冷却后探针（12:41:49.4，5 并发，库仍停） | 1 个放行 1.014s + 4 个 5–8ms 短路（与 M5 语义一致：HALF_OPEN 单探针） |
| 恢复 | 12:41:53.1 启动 MySQL；**12:41:56.4 自愈**（18.6ms），≈3.2s（首探针即成功） |

### 1.3 对比结论

- 两种模式在「10 并发首批全部慢、随后毫秒短路」的**外部形态几乎一致**——因为 10 个请求都在统计更新前进入，各自跑完 ~1s；
- 判定语义不同：local 是「连续失败 ≥5」计数模型；sentinel 是「1s 窗口内 RT>800ms 的请求占比 ≥0.5 且请求数 ≥5」，状态机、窗口、探活由框架维护；
- 自愈墙钟时间由 MySQL 就绪时刻与 5s 熔断窗口共同决定（sentinel 本轮多吃了 1 个窗口：首次探针撞上库未就绪），**不是算法差异**。

## 2. 实验 2 · 停 Redis：策略错配现场

### 2.1 sentinel 模式（慢调用比例无感）

| 阶段 | 实测 |
|---|---|
| 停库 | 12:41:15.13 `docker stop flashrtb-redis` |
| 并发突发（10 并发 × 20） | 全部 3.0–7.8ms、200、`fallback=true`（RST/连接拒绝 fast-fail） |
| 完整响应抽检 | `candidateCnt=5`、`matchCnt=5`（DB 正常），`winner.adId=0`（兜底）、`priceMode=2` |
| 日志计数 | `Redis 扣减失败` 23 次，`Redis 熔断短路` **0 次** |
| 恢复 | 启动 Redis 后 +2s 首个请求仍兜底（连接未就绪），约 +4s 恢复真实竞价（8ms）→ **无熔断冷却参与** |

结论：Redis fast-fail 的 RT ~几毫秒，远低于 100ms 慢调用阈值，慢调用比例**永不触发**。
这不是 Sentinel 的 bug，是「策略与故障形态不匹配」：快速失败型故障应改用
`EXCEPTION_COUNT / EXCEPTION_RATIO`。`Tracer.traceEntry` 埋点已在 Gate 内，随时可做教程可选实验 2B（本轮未跑）。

### 2.2 local 模式（连续失败 5 次开闸）

第一轮（停库后立即打，撞上容器关停竞态）：

- 前 10 个请求 ~410ms（Lettuce 命令超时 200ms ×2：预算扣减 + 兜底读 `fallback:ad`），全部失败 → 达阈值开闸；
- 后 10 个 ~205ms（熔断短路，但兜底路径仍要读一次 Redis 并再付 200ms 超时）；
- 日志：`Redis 扣减失败` +10，`Redis 熔断短路` +10。

第二轮（停库后等 2s 再打，剔除关停竞态）：

| 阶段 | 实测 |
|---|---|
| 停库 | 12:43:47.90，sleep 2 后突发 10 并发 × 20 |
| 结果 | 5 次真实失败（3–10ms）后开闸，其余 15 次 3–10ms 短路；日志增量「失败 5 / 短路 15」 |
| 恢复 | 12:43:56.06 启动 Redis；首个探针撞上容器未就绪失败一次，再等 5s；**12:44:01.4 自愈**（13ms），≈5.4s |

### 2.3 对比结论

- **同一故障下 local 开闸、sentinel 不开闸**，正是两种策略对 fast-fail 的分野；
- 两轮 local 数据的 410/205ms 与 3–10ms 差异来自客户端状态（容器关停瞬间的 QueryTimeout vs 连接拒绝），**不是熔断器耗时**；
- 噪声提示：兜底路径 `FallbackService` 每次读 Redis `fallback:ad`——Redis 挂时兜底虽可用，但每请求仍付一次读失败成本（fast-fail ~ms 或超时 200ms）；
- 另一噪声：长停机（~34s）后 Lettuce 重连退避可把「客户端重新可用」推后约 30s（第一轮自愈 ~33s 的主因），恢复时间要以「客户端可用 + 熔断窗口」两段解释，不能全记在熔断器头上。

## 3. 实验 3 · 隔离性

| 场景 | 证据 |
|---|---|
| 停 Redis 期间 DB 资源 | `candidateCnt=5`、无新增 `DB 熔断短路` → `db:candidates` 未被牵连 |
| 停 MySQL 期间 Redis 资源 | `Redis 熔断短路` 计数不变；MySQL 恢复后首个成功请求即正常扣减（Redis 从未开闸） |
| 资源维度 | Sentinel 统计按 resource 独立：`db:candidates` / `redis:budget` 各自窗口、各自状态 |

## 4. 数据表变化（实验副产物）

| 表 | 实验前（M7 结束） | 实验后 |
|---|---|---|
| bid_log | 200 | 307（+107；MySQL 停服窗口刷盘失败丢批，实际请求约 161） |
| billing_event | 2130 | 2291（+161，与请求量吻合） |
| processed_event | 6390 | 6873（+483 = 161 × 3 消费组） |
| ad_freq 计数和 | 2130 | 2291 |

收尾状态：三容器 healthy；8080 应用已停止；`budget:*` / `spent:*` 已清空（下次请求按种子重播种）；`fallback:ad` 保留。

## 5. 复述三题（待用户口头回答）

1. 为什么选慢调用比例而不是异常比例？哪些故障形态它看不到（本项目里有实例）？
2. `SphU.entry()/exit()` 的 RT 边界在哪？`BlockException` 为什么不能算失败？
3. `timeWindow` 与 `statIntervalMs/minRequestAmount` 分别控制什么？和自写熔断「连续失败 5 次」的本质差异？

### 参考要点（AI 草稿，口头复述仍待做）

1. 本项目主故障形态是「变慢」：停 MySQL 时请求 ~1s 超时，慢调用比例语义天然对齐；但停 Redis 是 RST fast-fail（~5ms），慢调用比例完全无感——实验 2 的 0 次短路就是证据；快速失败型故障需 `EXCEPTION_COUNT/RATIO`。
2. RT 是 entry 成功获取到 `entry.exit()` 的墙钟时间，含 action 全段；`BlockException` 表示未放行、本次没触达下游，若计入失败会刷新统计/冷却，导致冷却期永远走不完（自写版同理：`enter()` 必须写在 try 外）。
3. `timeWindow` 是熔断打开后的持续时长（秒）；`statIntervalMs` 是统计窗口长度，`minRequestAmount` 是窗口内最小请求数（不够不判定）。与「连续失败 5 次」的本质差异：自写是逐次计数的确定性状态机，Sentinel 是窗口内比例统计 + 框架状态机；前者对慢但不报错无感，后者按 RT 判定。

## 6. 本轮未做 / 待办

- 可选实验 2B（`redis:budget` 加异常数规则，验证 `Tracer` 埋点）未跑；
- 复述三题口头自述与抽查待做；
- AGENTS.md 里程碑进度与「下一步」由用户自行更新（按约定不代改）。
