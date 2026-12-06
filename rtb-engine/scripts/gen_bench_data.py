#!/usr/bin/env python3
"""M9 造数：10 万广告 / 40 万定向，生成两份 CSV 供 LOAD DATA 导入。

组合设计（与教程一致）：
  10 地域 × 7 年龄段 × 2 性别 × 5 类目 = 700 个组合；
  10 万广告 / 700 ≈ 142 条/组合，落在压测目标命中区间 50-200。
每条广告铺 4 条定向（地域/年龄/性别/兴趣）→ 40 万行。
所有广告日预算 10 万——压测中途预算耗尽是 M7 踩过的坑，
会让请求路径从「扣款成功」变成「连续 fall-through」，两轮不可比。

用法：
  python3 scripts/gen_bench_data.py /tmp/m9-data
  # 产出 /tmp/m9-data/ads.csv 与 /tmp/m9-data/targets.csv（无表头）
"""

import csv
import os
import sys

REGIONS = ["110000", "310000", "440000", "330000", "510000",
           "320000", "420000", "370000", "610000", "500000"]
AGES = ["18-24", "25-30", "31-35", "36-40", "41-45", "46-50", "51+"]
GENDERS = ["male", "female"]
CATEGORIES = ["travel", "game", "shopping", "finance", "education"]
INTERESTS = ["sports", "music", "reading", "tech", "finance"]

AD_COUNT = 100_000


def main() -> None:
    out_dir = sys.argv[1] if len(sys.argv) > 1 else "/tmp/m9-data"
    os.makedirs(out_dir, exist_ok=True)

    with open(os.path.join(out_dir, "ads.csv"), "w", newline="") as fa, \
            open(os.path.join(out_dir, "targets.csv"), "w", newline="") as ft:
        # LOAD DATA 默认只按 \n 分行；csv.writer 默认写 \r\n，
        # 会把 \r 粘进最后一个字段（dim_value 变成 '110000\r'），必须显式改行尾
        ad_w = csv.writer(fa, lineterminator="\n")
        tgt_w = csv.writer(ft, lineterminator="\n")

        for i in range(AD_COUNT):
            ad_id = i + 1
            region = REGIONS[i % 10]
            age = AGES[(i // 10) % 7]
            gender = GENDERS[(i // 70) % 2]
            category = CATEGORIES[(i // 140) % 5]
            bid = 0.30 + (i % 100) * 0.01

            # 标题保持 ASCII：避开容器内 mysql 客户端 latin1 的坑
            ad_w.writerow([ad_id, 1 + i % 1000, f"bench-ad-{ad_id}",
                           category, f"{bid:.4f}", "100000.00", 1])
            tgt_w.writerow([ad_id, 1, region])
            tgt_w.writerow([ad_id, 2, age])
            tgt_w.writerow([ad_id, 3, gender])
            tgt_w.writerow([ad_id, 4, INTERESTS[i % 5]])

    print(f"ads={AD_COUNT}, targets={AD_COUNT * 4}, out={out_dir}")


if __name__ == "__main__":
    main()
