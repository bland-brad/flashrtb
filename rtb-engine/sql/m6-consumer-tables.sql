-- =====================================================================
-- M6 增量建表（可安全用于已有数据的 rtb 库）
-- =====================================================================
-- schema.sql 是全新库的全量脚本（含 ad / ad_target 的 DROP）；
-- 已有数据的库只执行本文件——仅涉及 M6 新增的 4 张旁路表。
--
-- 注意：本文件会 DROP 这 4 张消费表（重跑等于清空消费侧数据），
--       但不会触碰 ad / ad_target / 预算 Redis key。
--
-- 执行：
--   docker exec -i flashrtb-mysql mysql -uroot rtb < sql/m6-consumer-tables.sql
-- =====================================================================

USE rtb;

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
