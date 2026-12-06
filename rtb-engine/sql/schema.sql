-- =====================================================================
-- M2 权威 DDL：广告 + 定向倒排（后续里程碑在本文件追加表）
-- =====================================================================
-- 注意：本文件含 DROP TABLE，只允许在全新库执行；库中有数据后不要重跑。
-- 执行（必须带 utf8mb4）：
--   docker exec -i flashrtb-mysql mysql -uroot --default-character-set=utf8mb4 < sql/schema.sql
-- =====================================================================

CREATE DATABASE IF NOT EXISTS rtb
  DEFAULT CHARACTER SET utf8mb4
  DEFAULT COLLATE utf8mb4_0900_ai_ci;

USE rtb;

DROP TABLE IF EXISTS ad_target;
DROP TABLE IF EXISTS ad;

-- ---------------------------------------------------------------------
-- ad · 广告
--   bid / daily_budget 用 DECIMAL 不用 DOUBLE：金额不能有浮点误差
--   本阶段刻意不给检索路径建索引：200 行规模下全表扫描成本可忽略，
--   保留“慢基线”，M9 再按 EXPLAIN 决定要不要加索引。
-- ---------------------------------------------------------------------
CREATE TABLE ad (
  id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  advertiser_id INT UNSIGNED    NOT NULL COMMENT '广告主 ID',
  title         VARCHAR(128)    NOT NULL COMMENT '创意标题',
  category_code VARCHAR(32)     NOT NULL COMMENT '行业类目',
  bid           DECIMAL(10,4)   NOT NULL COMMENT '单次展示出价（元）',
  daily_budget  DECIMAL(12,2)   NOT NULL COMMENT '日预算（元）',
  status        TINYINT         NOT NULL DEFAULT 1 COMMENT '1在投 2暂停 3已耗尽',
  created_at    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  updated_at    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
  PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='广告';

-- ---------------------------------------------------------------------
-- ad_target · 定向条件倒排
--   dim_type: 1 地域 / 2 年龄段 / 3 性别 / 4 兴趣
--
--   idx_dim_lookup (dim_type, dim_value, ad_id)：
--     竞价检索是「条件 → 广告」的倒排查询。dim_type + dim_value 等值前缀
--     定位到行，ad_id 直接供 JOIN 使用（覆盖索引，不用回表）。
--   uk_ad_dim (ad_id, dim_type, dim_value)：
--     管理端「广告 → 条件」正排查询（WHERE ad_id = ? 走最左前缀），
--     同时防止同一广告同一维度重复写入同一取值。
--
--   不建外键：倒排表写入量大，外键约束带来写入放大，
--   关联完整性由应用层保证（上游同样取舍）。
-- ---------------------------------------------------------------------
CREATE TABLE ad_target (
  id        BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  ad_id     BIGINT UNSIGNED NOT NULL COMMENT '广告 ID',
  dim_type  TINYINT         NOT NULL COMMENT '1地域 2年龄段 3性别 4兴趣',
  dim_value VARCHAR(64)     NOT NULL COMMENT '定向值，如 110000 / 25-30 / male',
  PRIMARY KEY (id),
  UNIQUE KEY uk_ad_dim (ad_id, dim_type, dim_value),
  KEY idx_dim_lookup (dim_type, dim_value, ad_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='定向条件倒排';

-- =====================================================================
-- M6 旁路消费表（计费对账 / 小时聚合 / 幂等去重 / 频次）
-- 注意：与上面的表一样，DROP 只适用于全新库；
--       已有数据的库请执行 sql/m6-consumer-tables.sql（只动这 4 张表）。
-- =====================================================================

DROP TABLE IF EXISTS billing_event;
CREATE TABLE billing_event (
  event_id      VARCHAR(64)   NOT NULL COMMENT '事件唯一 ID',
  ad_id         BIGINT        NULL     COMMENT '广告 ID',
  advertiser_id INT           NULL     COMMENT '广告主 ID',
  pay_price     DECIMAL(12,4) NULL     COMMENT '实际扣费（兜底事件为 NULL）',
  ts            BIGINT        NULL     COMMENT '事件时间戳（毫秒）',
  PRIMARY KEY (event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='M6 计费对账明细';

DROP TABLE IF EXISTS bid_stat_hourly;
CREATE TABLE bid_stat_hourly (
  stat_hour   VARCHAR(16)   NOT NULL COMMENT '整点小时 yyyy-MM-dd HH:00',
  ad_id       BIGINT        NOT NULL COMMENT '广告 ID',
  impressions INT           NOT NULL DEFAULT 0 COMMENT '曝光数',
  spend       DECIMAL(14,4) NOT NULL DEFAULT 0 COMMENT '消耗',
  PRIMARY KEY (stat_hour, ad_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='M6 小时聚合';

DROP TABLE IF EXISTS processed_event;
CREATE TABLE processed_event (
  event_id VARCHAR(64) NOT NULL COMMENT '事件唯一 ID',
  grp      VARCHAR(32) NOT NULL COMMENT '消费组标识',
  PRIMARY KEY (event_id, grp)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='M6 消费幂等去重';

DROP TABLE IF EXISTS ad_freq;
CREATE TABLE ad_freq (
  ad_id BIGINT NOT NULL COMMENT '广告 ID',
  cnt   INT    NOT NULL DEFAULT 0 COMMENT '曝光频次',
  PRIMARY KEY (ad_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='M6 曝光频次';

-- =====================================================================
-- M7 竞价明细（异步落库；明细可丢）
-- 注意：与上面的表一样，DROP 只适用于全新库；
--       已有数据的库请执行 sql/m7-bid-log.sql（只动这一张表）。
-- =====================================================================

DROP TABLE IF EXISTS bid_log;
CREATE TABLE bid_log (
  id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  request_id     CHAR(32)        NOT NULL COMMENT '请求 ID（32 位无连字符 UUID）',
  ad_id          BIGINT          NULL     COMMENT '胜出广告 ID（兜底时也为兜底广告；空广告为 NULL）',
  advertiser_id  INT             NULL     COMMENT '广告主 ID',
  slot_code      VARCHAR(32)     NOT NULL COMMENT '广告位',
  region         VARCHAR(16)     NOT NULL COMMENT '地域码',
  age            TINYINT         NOT NULL COMMENT '年龄',
  gender         TINYINT         NOT NULL COMMENT '性别 0=未知 1=男 2=女',
  candidate_cnt  INT             NOT NULL COMMENT '候选数',
  match_cnt      INT             NOT NULL COMMENT '定向命中数',
  has_ad         TINYINT         NOT NULL COMMENT '是否返回广告 1/0',
  win_bid        DECIMAL(10,4)   NULL     COMMENT '胜出者出价（元）',
  pay_price      DECIMAL(10,4)   NULL     COMMENT '成交价（元；兜底不计费为 NULL）',
  cost_ms        INT             NOT NULL COMMENT '整请求耗时（ms）',
  candidate_cost INT             NOT NULL COMMENT '候选检索耗时（ms）',
  bill_cost      INT             NOT NULL COMMENT '计费耗时（ms）',
  bid_at         DATETIME(3)     NOT NULL COMMENT '竞价时间（毫秒精度）',
  PRIMARY KEY (id),
  UNIQUE KEY uk_request (request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='M7 竞价明细（可丢）';
