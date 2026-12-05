#!/usr/bin/env bash
# M3 预算扣减实验：复现超扣（naive）/ 验证修复（lua）
#
# 用法: ./m3-budget-stress.sh <naive|lua> [请求数=200] [并发=20]
# 前提: flashrtb-mysql / flashrtb-redis 容器已启动；
#       应用已以对应 rtb.budget.mode 启动（启动时读取，切换需重启）。
# 假设: 请求命中胜者 ad 6（M2 种子数据：出价 0.75 元、日预算 10 元）。
set -euo pipefail

MODE=${1:-naive}
REQS=${2:-200}
CONC=${3:-20}

AD_ID=6
BUDGET_CENTS=1000                           # ad 6 日预算 10.00 元
BID_CENTS=75                                # ad 6 出价 0.75 元（改过种子数据需同步改这里）
EXPECT_WINS=$((BUDGET_CENTS / BID_CENTS))   # 13
EXPECT_BAL=$((BUDGET_CENTS % BID_CENTS))    # 25
EXPECT_SPENT=$((EXPECT_WINS * BID_CENTS))   # 975

DAY=$(date +%Y%m%d)
OUT=/tmp/m3_${MODE}.jsonl
URL=http://127.0.0.1:8080/bid
BODY='{"slotCode":"slot-01","region":"110000","age":28,"gender":1,"categoryCode":"travel"}'

echo "== M3 实验（${MODE}）：${REQS} 请求 / ${CONC} 并发 =="
echo "提示：确认应用当前模式为 ${MODE}，否则标注与现象不符"

# 预检：应用与依赖健康才开跑（Redis 挂掉时 health 返回 503）
curl -sf http://127.0.0.1:8080/actuator/health >/dev/null \
  || { echo "应用不可用或依赖不健康：先启动 mysql/redis 与应用"; exit 1; }

# 重置起点：每轮必须清 key，否则上一轮余额会污染本轮结果
docker exec flashrtb-mysql mysql -uroot rtb -e "UPDATE ad SET daily_budget=10.00 WHERE id=${AD_ID};"
docker exec flashrtb-redis redis-cli DEL "budget:${AD_ID}:${DAY}" "spent:${AD_ID}:${DAY}" >/dev/null

rm -f "$OUT"
SECONDS=0
seq 1 "$REQS" | xargs -P "$CONC" -I{} curl -s -w '\n' -X POST "$URL" \
  -H 'Content-Type: application/json' -d "$BODY" >> "$OUT"
ELAPSED=$SECONDS

# hasAd:true 出现次数 = 成交次数（-o 按出现次数统计，不依赖 JSON 行边界）
WINS=$(grep -o '"hasAd":true' "$OUT" | wc -l | tr -d ' ' || true)
BAL=$(docker exec flashrtb-redis redis-cli GET "budget:${AD_ID}:${DAY}")
SPENT=$(docker exec flashrtb-redis redis-cli GET "spent:${AD_ID}:${DAY}")

echo "---"
echo "耗时:        ${ELAPSED}s"
echo "成功次数:    ${WINS}（理论安全值 ${EXPECT_WINS}）"
echo "budget 余额: ${BAL:-<空>} 分（理论 ${EXPECT_BAL}）"
echo "spent:       ${SPENT:-<空>} 分（理论 ${EXPECT_SPENT}）"

if [[ "$BAL" =~ ^-?[0-9]+$ ]] && { [ "$WINS" -gt "$EXPECT_WINS" ] || [ "$BAL" -lt 0 ]; }; then
    echo "判定: 超扣复现——卖了 ${WINS} 次，但预算只够 ${EXPECT_WINS} 次"
elif [ "$WINS" -eq "$EXPECT_WINS" ] && [ "$BAL" = "$EXPECT_BAL" ] && [ "$SPENT" = "$EXPECT_SPENT" ]; then
    echo "判定: 精确无超扣（成交 ${EXPECT_WINS} 次 / 余额 ${EXPECT_BAL} 分 / 消耗 ${EXPECT_SPENT} 分）"
else
    echo "判定: 未达理论值——排查起点污染、请求失败、mode 与标注不一致、是否跨零点"
fi
