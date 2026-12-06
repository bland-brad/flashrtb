# flashrtb · 从零实现的 RTB 实时竞价引擎

> 毫秒级竞价主链路（候选检索 → Redis 预算扣减 → Vickrey 二价 → 返回）+ 异步旁路（计费事件 Kafka / 竞价明细有界队列）。
> 参考开源项目 [Dzq-corder/rtb-bidding-engine](https://github.com/Dzq-corder/rtb-bidding-engine)（MIT）的公开设计，**独立实现**并按 M0–M9 里程碑逐步演进，每一步都有实验数据。

## 核心特性

- **二价计费（Vickrey）**：成交价 = `min(自价, 次高 + 最小加价)`，预算不足时 fall-through 到下一候选，并补了确定性二级排序
- **预算原子扣减**：先 naive 实现复现并发超扣，再用 Redis Lua 原子化（超扣 20 次 → 0 次）
- **韧性**：超时下沉（SQL hint / MyBatis / Lettuce）、按依赖隔离的熔断（自写实现与 Sentinel 慢调用比例可切换）、兜底广告
- **数据分级**：计费事件走 Kafka（至少一次 + `processed_event` 幂等去重，不可丢）；竞价明细走本地有界队列（可丢、攒批刷盘）
- **可量化优化**：10 万广告规模下，复合索引 92→155 QPS，热点组合缓存 ~16k QPS（同机口径，见下文）

## 技术栈

Java 17 · Spring Boot 3.2.5 · MyBatis · MySQL 8.0 · Redis 7（Lua）· Kafka 3.7（KRaft）· Sentinel 1.8.6 · Docker Compose

## 架构

```
流量方 ──POST /bid──► BidController
                          │
                          ▼
                      BidService ────────────── 兜底广告（任何失败收敛）
                          │
        ┌─────────────────┼──────────────────┐
        ▼                 ▼                  ▼
   候选检索          预算扣减(Redis Lua)   二价计费
 MySQL + MyBatis     原子扣减 + fall-through   Vickrey
 （热点组合缓存）
        └─────────────────┴──────────────────┘
                          ▼
                同步返回（SLA 预算 1000ms）
                          │
          ┌───────────────┴───────────────┐
          ▼                               ▼
  Kafka: bid_event（不可丢）        本地有界队列（可丢）
  3 消费组 + 幂等去重               bid_log 攒批刷盘（offer 满即丢）
  billing-recon / hourly-preagg / freq-antifraud
```

## 里程碑与关键证据

| 阶段 | 内容 | 关键数据 |
|---|---|---|
| M0 | 自写全栈 compose（MySQL/Redis/Kafka） | 三容器 healthy、仅命名卷 |
| M1 | Spring Boot 骨架 + `/bid` 契约 | `hasAd=true`、空 body 400 |
| M2 | 定向倒排表 + MyBatis 检索下推 | 200 广告/800 定向；`eq_ref` + 覆盖索引；确定性 tie-break |
| M3 | 预算扣减 naive → Lua | 超扣 20 次/-500 分 → 13 次成交/余额 25 分 |
| M4 | Vickrey 二价 + fall-through | 常规 0.51 / fall-through 0.31 / 单候选 0.75 |
| M5 | 超时 + 双熔断 + 兜底 | 停 MySQL 1.01s → 熔断短路 4-5ms；空广告率 100% → 0% |
| M6 | Kafka 三消费组 + 幂等 | 位点重放零计数变化；`max.block.ms` 修复 60s 阻塞 |
| M7 | 明细异步落库 | A/B 27.6/166.4ms → 19.1/146.2ms；停机 drain 670ms 不丢 |
| M8 | Sentinel 替换自写熔断 | 停 Redis fast-fail：local 开闸 / Sentinel 慢调用比例 0 开闸（策略匹配问题） |
| M9 | 10 万数据压测 + 优化 | 基线 92 QPS/P99 856ms → 索引 155 → 缓存 ~16k QPS/P99 5ms |

## 压测结果（同机口径，仅用于 A/B 对比）

数据：10 万广告 / 40 万定向，测试组合命中 143；`ab -n 2000 -c 50 -k`，warmup 不计入、每轮重置预算、双轮取中位。

| 配置 | QPS | P50 | P99 |
|---|---|---|---|
| 基线（全表扫 + filesort） | 92–98 | ~520ms | 680–856ms |
| + 复合索引 `(status, category_code, bid, id)` | 154–157 | ~320ms | 428–481ms |
| + 热点组合缓存（TTL 2s，命中率 99.95%） | **15.3k–16.3k** | **3ms** | **5ms** |

> 注意：ab 与应用同机抢 12 核 CPU，16k 是「同机上限」性质的结果；缓存收益在单请求压测下是命中率上界，真实流量越分散收益越低。完整方法与原始数据见 `docs/M9-压测与优化-实验记录.md`。

## 快速开始

前置：Docker Desktop（建议 ≥8G）、JDK 17、Maven 3.9+。

```bash
cd rtb-engine
docker compose up -d                 # MySQL / Redis / Kafka

# 建表 + 200 条演示数据（schema 含 DROP，仅用于全新库）
docker exec -i flashrtb-mysql mysql -uroot --default-character-set=utf8mb4 < sql/schema.sql
docker exec -i flashrtb-mysql mysql -uroot --default-character-set=utf8mb4 rtb < sql/seed.sql

mvn spring-boot:run

curl -s http://127.0.0.1:8080/actuator/health
curl -s -X POST http://127.0.0.1:8080/bid -H 'Content-Type: application/json' \
  -d '{"slotCode":"slot-01","region":"110000","age":28,"gender":1,"categoryCode":"travel"}'
```

测试：`mvn test`。压测数据复现：

```bash
python3 scripts/gen_bench_data.py /tmp/m9-data
# 按 docs/M9-压测与优化-实验记录.md §10 的 LOAD DATA 命令导入
./scripts/m9-bench.sh baseline 2 2000 50
```

## 设计取舍

- **数据分级**：判定标准是「丢了有没有业务后果」。计费事件走 Kafka + 幂等；竞价明细允许丢弃，绝不阻塞主链路。
- **二价 + fall-through**：次高价取排序中的下一条（与其预算无关）；`min` 封顶保证成交价不高于自价。
- **超时三层**：Hikari 连接 1s / SQL hint 800ms + MyBatis 1s / Redis 200ms / 整链 deadline 1s。
- **熔断策略必须匹配故障形态**：慢调用比例适合 DB 超时；Redis RST 快速失败要用异常比例/异常数（M8 实测对比）。
- **缓存代价**：TTL 2s 内新广告/改价不可见；缓存只存候选列表，预算扣减仍每请求走 Lua，原子性不被绕过。

## 已知限制

- 压测为同机口径，16k QPS 不是服务真实容量，需独立压测机复测；
- 极端负载下 Kafka 消费会积压（重放/追平后计数一致，不是丢失）；
- 单机 Kafka + fire-and-forget：停机窗口事件会丢，生产应加 outbox / 本地重试；
- 缓存为进程内 TTL 缓存（组合数有界、未做容量淘汰），多实例部署需改分布式缓存或广播失效。

## 目录结构

```
flashrtb/
├── rtb-engine/     # Spring Boot 项目（src / sql / scripts / compose）
├── docs/           # M0–M9 教程、实验记录、复述题库
├── _references/    # 上游参考项目（只读，未纳入版本管理）
├── AGENTS.md       # 学习工作区约定与进度
└── README.md
```

## 文档索引

- 逐阶段教程与实验记录：`docs/M0-环境重建.md` … `docs/M9-压测与优化-实验记录.md`
- 系统串讲：`docs/M0-M3-系统串讲.md`
- 数据库设计：`docs/数据库表设计.md`
- 复述题库：`docs/复述-M3-M4-M5.md`、`docs/复述-M6.md` 及 M7–M9 实验记录末节

## 致谢与许可

本项目参考 [Dzq-corder/rtb-bidding-engine](https://github.com/Dzq-corder/rtb-bidding-engine) 的公开设计与文档（MIT License，Copyright (c) 2026 Dzq-corder），代码为学习目的的独立实现；参考项目的 MIT 许可与版权声明见 `_references/rtb-bidding-engine/LICENSE`。
