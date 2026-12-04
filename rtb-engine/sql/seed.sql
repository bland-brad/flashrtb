-- =====================================================================
-- M2 演示造数：200 条广告 + 800 条定向（每条广告 4 个维度）
-- =====================================================================
-- 执行（必须带 utf8mb4，否则中文双重编码）：
--   docker exec -i flashrtb-mysql mysql -uroot --default-character-set=utf8mb4 rtb < sql/seed.sql
--
-- 组合规则（i = 0..199）：
--   地域   i % 5
--   年龄段 (i DIV 5) % 4    -> 只铺 18-24 / 25-30 / 31-35 / 36-40 四个桶
--   性别   (i DIV 20) % 2
--   兴趣   (i DIV 40) % 5   -> 扩展维度，本阶段检索不用
--   类目   i % 5            -> travel / game / shopping / finance / education
--   出价   0.50 + (i % 4) * 0.25，刻意制造并列，用于验证二级排序
--
-- 验证请求 region=110000, age=28(25-30), gender=1(male), category=travel：
-- 期望命中 5 条（广告 6 / 46 / 86 / 126 / 166），出价全部并列 0.75；
-- 只有当 ORDER BY 带 id 二级排序时，胜者才稳定是 id 最小的 6。
-- =====================================================================

USE rtb;

-- 固定主键 INSERT，重跑前必须先清空
TRUNCATE TABLE ad_target;
TRUNCATE TABLE ad;

INSERT INTO ad (id, advertiser_id, title, category_code, bid, daily_budget, status)
WITH RECURSIVE seq AS (
  SELECT 0 AS i
  UNION ALL
  SELECT i + 1 FROM seq WHERE i < 199
)
SELECT s.i + 1,
       1 + (s.i % 50),
       CONCAT('演示创意-', s.i + 1),
       ELT(1 + (s.i % 5), 'travel', 'game', 'shopping', 'finance', 'education'),
       ROUND(0.50 + (s.i % 4) * 0.25, 4),
       ELT(1 + (s.i % 4), 100.00, 200.00, 500.00, 1000.00),
       1
FROM seq s;

INSERT INTO ad_target (ad_id, dim_type, dim_value)
WITH RECURSIVE seq AS (
  SELECT 0 AS i
  UNION ALL
  SELECT i + 1 FROM seq WHERE i < 199
)
SELECT s.i + 1,
       d.dim_type,
       CASE d.dim_type
         WHEN 1 THEN ELT(1 + (s.i % 5), '110000', '310000', '440000', '330000', '510000')
         WHEN 2 THEN ELT(1 + ((s.i DIV 5) % 4), '18-24', '25-30', '31-35', '36-40')
         WHEN 3 THEN ELT(1 + ((s.i DIV 20) % 2), 'male', 'female')
         ELSE ELT(1 + ((s.i DIV 40) % 5), 'sports', 'music', 'reading', 'tech', 'finance')
       END
FROM seq s
CROSS JOIN (
  SELECT 1 AS dim_type UNION ALL
  SELECT 2 UNION ALL
  SELECT 3 UNION ALL
  SELECT 4
) d;
