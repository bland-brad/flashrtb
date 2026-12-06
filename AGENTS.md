# AGENTS.md · flashrtb 学习工作区

## 项目背景

- 目标：**从零实现**一个 RTB 实时竞价引擎。`_references/rtb-bidding-engine`（MIT 开源）只作蓝图与对照，不整段复制；最终产出能写进简历、能扛面试追问的项目。
- 学习方式：用户亲手做（读、写、跑、下结论），AI 只发任务卡、追问、review。用户明确要求时才代做，且只做被点名的部分。
- 用户画像：Java 后端求职者；Redis 有基础，Kafka / 熔断在补课；交流使用中文。
- 总原则：能讲、能改、有数据。参考项目 M1→M9 的演进注释是理解设计取舍的核心材料。

## 目录结构

```
flashrtb/
├── _references/rtb-bidding-engine/   # 上游参考项目，只读蓝图（含完整实现、sql、设计文档）
├── rtb-engine/                        # 从零实现的项目：Spring Boot 3.2.5 + compose + sql + scripts/ 压测脚本
├── docs/                              # 学习笔记与实验记录（M0–M9）
├── .gitignore                         # 忽略 _references/ 与 target/
└── AGENTS.md
```

## 环境（2026-12-06 在用）

| 项 | 状态 |
|---|---|
| JDK 17 / Maven 3.10.2 | 已装 |
| Docker Desktop | 运行中，VM 内存约 8.3G |
| 镜像 | `mysql:8.0` / `redis:7-alpine` / `apache/kafka:3.7.0` 本地已有，无需重拉 |
| 容器 / 数据卷 | flashrtb-mysql / flashrtb-redis / flashrtb-kafka 三容器 healthy、仅命名卷；`rtb` 库含 ad/ad_target（200/800）与 M6 四张消费表；Kafka 主题 `bid_event` 3 分区 |
| 当前数据状态 | M9 实验后：ad/ad_target=100000/400000（压测数据集，可 `sql/seed.sql` 恢复 200 条演示数据）；bid_log=97513；billing_event=49619 / processed_event=148857（=49619×3）/ ad_freq 计数和=49619；Kafka 三组仍各有 49878 lag——应用在压测结束即停止、消费未追平，**重启应用会继续消费，不是丢失**；当日预算 key 已清空；8080 应用未运行 |
| 端口 | 3306 / 6379 / 9092 由容器映射；8080 应用端口（当前应用未运行） |

## 重建与开发时的已知坑

- Kafka 单节点 KRaft 三要素：`KAFKA_ADVERTISED_LISTENERS` 必须写 `localhost`（否则宿主应用连不上）；offsets / transaction 副本因子三项必须为 1；`KAFKA_HEAP_OPTS` 控制内存。
- 容器内 `mysql` 客户端默认 latin1：导入含中文的 SQL 必须加 `--default-character-set=utf8mb4`（错误存储 HEX 以 `C3A5` 开头，正确如 `E5889B...`）。
- 上游 compose 用 `rtb2-*` 命名并挂载 `./data:ro`，不要照抄；按自己的命名与目录组织。
- `all-schema.sql` 含 `DROP TABLE`，仅全新库执行；`seed-demo.sql` 是固定主键 INSERT，重跑前先 `TRUNCATE ad_target; TRUNCATE ad;`。
- 参考实现的二价计费在出价并列时没有确定性 tie-break（`ORDER BY a.bid DESC` 单列），自己实现时应补二级排序并说明理由。
- M6：Kafka 生产者 `max.block.ms` 默认 60s——停 Kafka 且元数据过期时 `send()` 同步阻塞，`/bid` 实测 60.1s；已设 200ms。fire-and-forget 只覆盖元数据可用后的异步发送。
- M6：`processed_event` 与 Kafka 位点是两套独立状态；重建/清空去重表后重放历史消息会重新计数（不是幂等失效）。
- M6：消费失败默认是有限次立即重试后跳过；已配 `DefaultErrorHandler`（2s × 30）并在耗尽后日志跳过。超过窗口仍会丢事件，生产用 DLT / outbox。
- M6：停机窗口事件必然丢失——`send()` 同步失败时消息未入 buffer，恢复后无补投；M7 的有界队列只服务可丢明细，不解决计费事件可靠性。
- M7：`batchUpdate` 必须配 `rewriteBatchedStatements=true`，否则驱动拆成逐条 INSERT，「批量」是假象。
- M7：队列满用 `offer()` 不用 `put()`；实测缩小容量不必然大量丢弃——linger 期间刷盘线程持续 `poll` 吸纳，队列持续满的前提是刷盘停摆（DB 慢查询/锁），做大丢弃实验要卡住刷盘线程。
- M7：A/B 压测每轮前必须清空当日预算 key，否则两轮请求路径构成不同（预算耗尽后全走兜底），数据不可比。
- M9：压测前必须扩数据（200 行下索引/缓存差异淹没在噪声里）；测试组合命中数控 50-200、预算设大并每轮重置。
- M9：A/B 前要排空后台负载——首跑缓存被 Kafka 消费积压污染（4.7k vs 复跑 16.3k QPS），整轮作废重跑。
- M9：索引可能通过「改变 join 顺序/代价模型」生效而不是被直接使用；用 EXPLAIN + DROP KEY 归因，不 FORCE INDEX。
- M9：Python `csv.writer` 默认 `\r\n`，`LOAD DATA` 按 `\n` 分行会把 `\r` 写进最后一个字段——COUNT 对但按值查询命中 0，造数后必须按值验证。
- M9：压测结束即停应用时消费者会有大量 lag（本次约 5 万/组）——是未追平，不是丢失；重启后核对。

## 实现里程碑

| 里程碑 | 内容 | 过关标准 |
|---|---|---|
| M0 环境重建 | 自写全栈 compose（MySQL 8 + Redis 7 + Kafka 3.7） | 三容器 healthy；mysql/redis 可连；命名卷无匿名卷 |
| M1 可运行骨架 | Spring Boot 3 工程 + health + `/bid` 硬编码返回 | curl 返回固定广告，`hasAd=true` |
| M2 候选检索 | 表结构 + 定向过滤下推 SQL + MyBatis | 200 广告 / 800 定向；EXPLAIN 走索引 |
| M3 预算扣减 | 先朴素扣减复现超扣，再用 Lua 原子扣减 | 并发超扣从 N 降到 0（有数据） |
| M4 二价计费 | Vickrey + fall-through 逐候选扣减 | 单候选 / 多候选成交价正确 |
| M5 韧性 | 超时下沉、熔断、兜底广告 | 停 Redis / MySQL 各有明确收敛路径 |
| M6 事件旁路 | Kafka 三消费组 + `processed_event` 幂等 | 重复投递只生效一次 |
| M7 明细异步落库 | 有界队列 + 攒批刷盘 | 主链路不阻塞，队列满丢弃 |
| M8 Sentinel | 自写熔断替换为 Sentinel | 同一故障演练对比开闸 / 自愈 |
| M9 压测与优化 | 基线 + 2-3 个可验证优化 + A/B | 每个数字可溯源到实验 |

## 协作规则

1. **学习以用户动手为主**：读代码、写代码、跑实验、下结论都由用户完成；AI 只发任务卡、追问、纠偏，不代读、不代写、不代跑。用户明确说「帮我执行 / 帮我写」时才接手，且只做被点名的部分。
2. **服务由用户启停**：容器启动/停止、应用运行、构建等操作先给命令清单，不代跑；用户明确说「你来」才执行。
3. **学习循环固定**：用户先读/先做 → 用自己的话复述 → AI 追问挖坑 → 跑实验验证。复述不过关不进入下一步。
4. **结论必须有证据**：性能与正确性结论只能来自实测（压测、日志、EXPLAIN、curl 输出），禁止「理论上更快」。
5. **只读边界**：`_references/` 不做任何修改；所有实现发生在自己创建的项目目录。
6. **git**：只在用户明确要求时提交；提交信息用中文。
7. **语言风格**：代码注释与文档用中文，解释 why 而不只是 what。
8. **开源合规**：保留参考项目的 MIT 与版权声明（见 `_references/.../LICENSE`）；简历表述为「参考开源实现独立开发」，不称照抄。

## 当前进度（2026-12-06）

- **M0 已完成**：自写 `rtb-engine/docker-compose.yml`（MySQL 8.0.46 / Redis 7 / Kafka 3.7 KRaft），三容器 healthy、仅命名卷；连通性验证通过。踩坑记录：Kafka 镜像声明了 `/etc/kafka/secrets`、`/mnt/shared/config` 两个 VOLUME，需显式覆盖否则产生匿名卷；Compose 重建默认复用匿名卷，需全新创建或 `-V`。
- M0 复述题与参考答案见 `docs/M0-环境重建.md`。
- **M1 已完成**：`rtb-engine/` Spring Boot 3.2.5 骨架（web / validation / actuator，无 Lombok）；`/bid` 硬编码契约验证通过（`priceMode=0`、`hasAd=true`、空 body 400）；根目录 `.gitignore` 忽略 `_references/` 与 `target/`。复述题与参考答案见 `docs/M1-可运行骨架.md`。
- **M2 已完成**：`ad` / `ad_target`（200 / 800），倒排索引 `idx_dim_lookup` + 唯一键 `uk_ad_dim`，MyBatis 检索下推与确定性二级排序。实测：age=28 命中 5 条、胜者稳定 ad 6（并列 0.75）；age=50 空结果；`EXPLAIN` 走 `uk_ad_dim` 的 `eq_ref`（非倒排索引，原因见文档）。技术与追问见 `docs/M2-候选检索.md`。
- **M3 实验完成（复述待答）**：接入 `spring-boot-starter-data-redis`；金额以分存、key 按天分桶（`budget:` / `spent:`，SET NX 播种 + 2 天 TTL）；naive 与 Lua 双实现由 `rtb.budget.mode` 分发（启动时读取，配错 fail-fast）；胜者扣减失败则本次 `hasAd=false`（fall-through 属 M4）。压测脚本 `rtb-engine/scripts/m3-budget-stress.sh`（健康预检 + 自动重置起点 + 对照理论值判定）。实测：naive 200/20 两轮超扣（20 次 / 余额 -500 分；14 次 / -50 分），500/50 反而不触发（竞态依赖到达时序）；lua 三组（含 500/50）全部 13 次 / 余额 25 分 / spent 975 分，连跑一致。数据、坑位与复述参考答案见 `docs/M3-预算扣减.md`。
- **M4 已完成（复述待答）**：二价定价 `min(自价, 次高 + 最小加价)` 抽为纯函数 `calcPrice`（4 个 JUnit 用例，断言用 compareTo）；配置 `rtb.min-increment=0.01`；BidService 改为逐候选循环、扣成交价 price、成功 `priceMode=1`，扣不动顺延下一候选（fall-through），全部扣不动才 `hasAd=false`。实验四场景全达标：常规 winner=6/payPrice=0.51、fall-through winner=46/payPrice=0.31、单候选 winner=6/payPrice=0.75、全失败 hasAd=false；实验后数据已恢复（bid=0.75/status=1、当日 key 清空）。两个实验发现：教程场景 1 须先下架 126/166（同为 0.75，否则次高变 0.75）；DEL budget 后 Lua 重播种会将 spent 一并归零，验收按增量。技术与复述参考答案见 `docs/M4-二价计费.md`。
- **M5 已完成（复述待答）**：三层超时落地（Hikari `connection-timeout=1000` / MyBatis 全局 `default-statement-timeout=3` + 热路径 XML `timeout="1"` / SQL hint `MAX_EXECUTION_TIME(800)` / Redis `200ms`）。自写熔断器 `CircuitBreaker`（TDD 6 单测；`enter()` 在 try 外、短路不计数、HALF_OPEN 单探针、时钟注入）+ `ResilienceConfig` 按依赖隔离双实例（DB / Redis）；`FallbackService`（`fallback:ad` 启动 SET NX 播种、无 TTL、读失败/坏 JSON 回退进程内静态常量、`enabled/force` 开关，Mockito 5 单测）；BidService 重构（`nanoTime` deadline、双熔断、六失败出口统一收敛 `buildFallback`，余额不足 false 继续 fall-through）。实测：单测 16/16；SLEEP+hint 对照 2.06s(返回 0) vs 0.86s(返回 1 被中断)；停 MySQL req1–5 各 ~1.01s（Hikari 1000ms 精确生效）、req6 起 4–5ms 熔断短路；停 Redis 因连接 RST 全程 fast-fail ~5ms（教程预期 200ms 不成立：200ms 是「连接存活但不响应」上限）；A/B `enabled=false` 空广告率 100% vs 兜底开启 0%；`force=true` 全量兜底不计费；32 次演练请求全部 200，每场恢复首探针即成功。副产物：ad6 当日预算累计耗尽后 fall-through 至 ad46（非故障，日志无熔断记录；如需恢复基线 `DEL budget:6:<yyyyMMdd>`）。四张数据表、偏差分析与 §5 三题参考答案见 `docs/M5-韧性-实验记录.md`。
- **M6 已完成（复述待答）**：Kafka 三消费组 + `processed_event(event_id, grp)` 幂等；`max.block.ms=200` 修复 send 元数据阻塞；新增 `DefaultErrorHandler`（2s × 30 退避，耗尽日志跳过）。实测：两轮重放第二轮零变化；停 Kafka 主链路 ~215ms 收敛、窗口事件全丢；失败重投演练（改名 billing_event）重试 3 次后恢复成功、无重复行。实验记录见 `docs/M6-事件旁路-实验记录.md`。
- **M7 已完成（复述待答）**：`BidDetailBuffer`（`ArrayBlockingQueue(10000)` + daemon 刷盘线程；batchSize=500 / flushMs=200 先到先刷，停留预算从第一条起算；offer 满即丢 + dropped 采样日志；失败整批丢弃不卡后续；destroy 先 join(3s) 再 drain）；BidService 三段计时（candidateCost / billCost / costMs）+ `done()` 统一出口入队；JDBC URL 加 `rewriteBatchedStatements=true`；`rtb.detail.sync-insert` 开关做 A/B；脚本 `scripts/m7-detail-stress.sh`。实测：干净 A/B（每轮重置预算）27.6/166.4ms vs 19.1/146.2ms，均 200/200 行；1000 请求分 14 批（~200ms 节奏，333 req/s 攒不满 500，batch-size 只是上限）；cap=10 实验 100/100 请求全 200、dropped=2、WARN 采样 1 条（队列持续满的前提是刷盘停摆，非常态）；SIGTERM 后 670ms 停机、bid_log=100/100（drain 生效）；M6 旁路零缺口（2130 事件 / 6390=2130×3）。记录与复述参考答案见 `docs/M7-明细异步落库-实验记录.md`。
- **M8 已完成（复述待答）**：新增 `BreakerGate` 抽象（`local` 纯委托 M5 `CircuitBreaker` 作 A/B 基线；`sentinel` 走 `SentinelBreakerGate`：entry/exit 圈 RT、`Tracer.traceEntry` 埋点、`BlockException → BreakerOpenException`），`SentinelRuleConfig` 仅在 `impl=sentinel` 时装载 `db:candidates` 800ms / `redis:budget` 100ms 两条慢调用比例规则（比例 0.5、窗口 1s、`timeWindow` 5s），`impl` 一键切换；只引 sentinel-core 1.8.6。实测：停 MySQL 并发 20——前 10 个 ~1.01s、后 10 个 6–23ms 短路（local 同形态 2–7ms），冷却后 5 并发仅 1 个探针放行（半开单探针），恢复自愈 7.4s（local 3.2s，均受 5s 窗口支配）；停 Redis——sentinel 23 次 fast-fail、**0 次开闸**（慢调用比例对 RST 无感，策略应换异常数/比例），local 连续 5 次失败即开闸（3–10ms、其余 15 次短路）；隔离性双向验证通过。噪声与数据表变化见 `docs/M8-Sentinel熔断-实验记录.md`。
- **M9 已完成（复述待答）**：10 万广告 / 40 万定向基线（命中 143），`ab -n 2000 -c 50 -k` 双轮。优化 A：复合索引 `idx_retrieval(status,category_code,bid,id)` 使执行计划翻转为倒排驱动，92→155 QPS、P99 856→428ms（索引本身未出现在访问路径，用 DROP KEY 归因验证）；A-2 `LIMIT 50` 无增益但保留作候选护栏；B：热点组合缓存（TTL 2s + Micrometer 命中率）→ 约 16k QPS、P99 5ms、命中率 99.95%；首跑因 Kafka 消费积压污染作废重跑；并发拐点 c=50–100。记录见 `docs/M9-压测与优化-实验记录.md`（含数据状态与复跑命令）。
- 下一步：求职收尾 —— README/LICENSE、M3-M9 口头复述与抽查、简历 bullet + 高频追问 + 模拟面试。
- M3-M9 复述参考答案已入 docs（M3-M5 见 `docs/复述-M3-M4-M5.md`，M6 见 `docs/复述-M6.md`，M7 见实验记录 §8，M8 见实验记录 §5，M9 见实验记录 §9）；AI 代答，口头自述与抽查仍待做（含检查点 1–4 的记账问题）。

## 本项目代码地图

- `rtb-engine/src/main/java/com/rtb/service/BidService.java` — 主链路 + 二价 + fall-through + 兜底 + 事件发送 + 明细计时/入队
- `service/BidDetailBuffer` — M7 明细异步落库（有界队列 + 攒批刷盘，sync-insert A/B 开关）
- `entity/BidLog` — bid_log 行映射
- `service/BudgetService` — Redis 扣减（naive / Lua 双实现开关）
- `service/FallbackService` — 兜底广告（enabled / force）
- `service/CandidateCacheService` — M9 热点组合缓存（TTL 2s + Micrometer 命中计数）
- `resilience/` — M8 BreakerGate 熔断抽象（local = M5 自写 CircuitBreaker 基线 / sentinel = Sentinel 慢调用比例）+ `SentinelRuleConfig` 规则装载 + 按依赖隔离的双实例装配
- `mq/BidEventPublisher`、`config/KafkaTopicConfig`、`config/KafkaErrorHandlerConfig`
- `consumer/` — billing-recon / hourly-preagg / freq-antifraud 三个消费组
- `sql/schema.sql`（全量）、`sql/seed.sql`、`sql/m6-consumer-tables.sql`（增量）、`sql/m7-bid-log.sql`（增量）、`sql/m9-retrieval-index.sql`
- `scripts/m3-budget-stress.sh` — M3 预算压测脚本
- `scripts/m7-detail-stress.sh` — M7 明细落库压测脚本（耗时 + 行数 + dropped 推算）
- `scripts/gen_bench_data.py` — M9 造数（10 万广告 / 40 万定向）
- `scripts/m9-bench.sh` — M9 压测封装（重置预算 → warmup → N 轮 ab）

## 参考代码地图（上游，只读）

- `_references/rtb-bidding-engine/src/main/java/com/rtb/service/BidService.java` — 主链路
- `_references/rtb-bidding-engine/src/main/java/com/rtb/service/BudgetService.java` — Lua 扣预算
- `_references/rtb-bidding-engine/src/main/java/com/rtb/service/BidDetailBuffer.java` — 异步落库
- `_references/rtb-bidding-engine/src/main/java/com/rtb/consumer/` — 三个消费组
- `_references/rtb-bidding-engine/sql/all-schema.sql` — 7 张表权威 DDL
- `_references/rtb-bidding-engine/数据库设计说明.md` — 数据分级与表设计
