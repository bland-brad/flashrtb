-- =====================================================================
-- M7 增量建表（可安全用于已有数据的 rtb 库）
-- =====================================================================
-- schema.sql 是全新库的全量脚本；已有数据的库只执行本文件。
-- 注意：本文件会 DROP bid_log（明细本就「可丢」，重跑等于清空历史明细），
--       不会触碰 ad / ad_target / M6 四张表 / 预算 Redis key。
--
-- 执行（库/表名含中文注释，建议带 utf8mb4）：
--   docker exec -i flashrtb-mysql mysql -uroot --default-character-set=utf8mb4 rtb < sql/m7-bid-log.sql
-- =====================================================================

USE rtb;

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
