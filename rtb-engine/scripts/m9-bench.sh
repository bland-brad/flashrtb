#!/usr/bin/env bash
# M9 压测脚本：重置预算 -> warmup -> N 轮 ab（固定 POST JSON）
#
# 用法: scripts/m9-bench.sh <label> [rounds] [requests] [concurrency]
#   例: scripts/m9-bench.sh baseline 2 2000 50
# 产物: /tmp/m9-<label>-r<N>.txt（原始 ab 输出留档）
#
# 每轮前重置 budget:*/spent:*：否则第一轮花掉的钱带到第二轮，
# 后半程预算耗尽会 fall-through，两轮请求路径不同（M7 踩过的坑）。
set -euo pipefail

LABEL=${1:?用法: m9-bench.sh <label> [rounds] [requests] [concurrency]}
ROUNDS=${2:-2}
N=${3:-2000}
C=${4:-50}
URL=${URL:-http://127.0.0.1:8080/bid}
BODY=/tmp/m9-bid.json
HEALTH=${HEALTH:-http://127.0.0.1:8080/actuator/health}

curl -sf "$HEALTH" >/dev/null || { echo "应用未就绪: $HEALTH"; exit 1; }

cat > "$BODY" <<'EOF'
{"slotCode":"slot-01","region":"110000","age":28,"gender":1,"categoryCode":"travel"}
EOF

reset_budgets() {
  docker exec flashrtb-redis sh -c \
    "redis-cli --scan --pattern 'budget:*' | xargs -r redis-cli DEL >/dev/null; \
     redis-cli --scan --pattern 'spent:*'  | xargs -r redis-cli DEL >/dev/null"
}

# warmup 不计入：JIT / 连接池 / 页缓存热身
reset_budgets
ab -n 200 -c 20 -k -p "$BODY" -T application/json "$URL" > "/tmp/m9-${LABEL}-warmup.txt" 2>&1

for r in $(seq 1 "$ROUNDS"); do
  reset_budgets
  ab -n "$N" -c "$C" -k -p "$BODY" -T application/json "$URL" > "/tmp/m9-${LABEL}-r${r}.txt" 2>&1
  sleep 2
done

echo "=== $LABEL (n=$N c=$C rounds=$ROUNDS) ==="
for f in /tmp/m9-"${LABEL}"-r*.txt; do
  echo "--- $f"
  grep -E 'Complete requests|Failed requests|Requests per second|Time per request|50%|90%|95%|99%' "$f"
done
