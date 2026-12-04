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
