#!/usr/bin/env bash
# M7 竞价明细异步落库压测：主链路延迟 + bid_log 落库行数
#
# 用法: ./m7-detail-stress.sh [请求数=200] [并发=20] [刷盘等待秒=1]
# 前提: flashrtb-mysql 容器已启动；rtb 库已执行 sql/m7-bid-log.sql；应用已启动。
# 说明: 脚本只测应用「当前配置」，A/B 模式由应用侧开关决定：
#       同步基线:   RTB_DETAIL_SYNC_INSERT=true mvn spring-boot:run
#       异步默认:   mvn spring-boot:run
#       队列满实验: RTB_DETAIL_QUEUE_CAP=10 RTB_DETAIL_FLUSH_MS=5000 mvn spring-boot:run
#                   （此时尾部明细可能 5s 后才刷，建议等待秒传 6）
#
# 输出文件: /tmp/m7_detail.tsv，每行 "http_code time_total"
set -euo pipefail

REQS=${1:-200}
CONC=${2:-20}
WAIT=${3:-1}                               # 刷盘是后台行为，查行数前留余量

URL=http://127.0.0.1:8080/bid
BODY='{"slotCode":"slot-01","region":"110000","age":28,"gender":1,"categoryCode":"travel"}'
OUT=/tmp/m7_detail.tsv

echo "== M7 实验：${REQS} 请求 / ${CONC} 并发 =="
echo "提示：确认应用当前 rtb.detail 配置（sync-insert 决定 A/B 模式），结果需标注对应模式"

# 预检：应用与依赖健康才开跑（Redis/Kafka 挂掉时 health 返回 503）
curl -sf http://127.0.0.1:8080/actuator/health >/dev/null \
  || { echo "应用不可用或依赖不健康：先启动 mysql/redis/kafka 与应用"; exit 1; }

# 重置明细表：本轮行数要能和请求数对账（重跑前必清）
docker exec flashrtb-mysql mysql -uroot rtb -e "TRUNCATE TABLE bid_log;" \
  || { echo "bid_log 不存在：先执行 sql/m7-bid-log.sql"; exit 1; }

rm -f "$OUT"
SECONDS=0
seq 1 "$REQS" | xargs -P "$CONC" -I{} curl -s -o /dev/null -w '%{http_code} %{time_total}\n' \
  -X POST "$URL" -H 'Content-Type: application/json' -d "$BODY" >> "$OUT"
ELAPSED=$SECONDS

OK=$(awk '$1 == 200' "$OUT" | wc -l | tr -d ' ')
sleep "$WAIT"
ROWS=$(docker exec flashrtb-mysql mysql -uroot rtb -N -e "SELECT COUNT(*) FROM bid_log;" | tr -d '[:space:]')

# 延迟统计：time_total 秒 → 毫秒；P99 取最近秩（第 ceil(0.99n) 个）
AVG_MS=$(awk '{s += $2} END {printf "%.1f", s / NR * 1000}' "$OUT")
P99_MS=$(awk '{print $2}' "$OUT" | sort -n | awk '{t[NR]=$1} END {
  idx = int(NR * 0.99); if (idx < NR * 0.99) idx++; if (idx < 1) idx = 1;
  printf "%.1f", t[idx] * 1000
}')
DROPPED=$((REQS - ROWS))

echo "---"
echo "总耗时:       ${ELAPSED}s"
echo "HTTP 200:     ${OK}/${REQS}"
echo "延迟:         平均 ${AVG_MS}ms / P99 ${P99_MS}ms（curl time_total，含网络与排队）"
echo "bid_log 行数: ${ROWS}/${REQS}"
echo "推算 dropped: ${DROPPED}（行数缺口：含队列满丢弃与尚未刷完的尾部）"

if [ "$OK" -ne "$REQS" ]; then
    echo "判定: 有请求未返回 200——先排查应用/依赖，与丢弃无关"
elif [ "$ROWS" -eq "$REQS" ]; then
    echo "判定: 全量落库（明细「可丢」是上限语义，正常负载应一条不丢）"
elif [ "$ROWS" -gt "$REQS" ]; then
    echo "判定: 行数超过请求数——检查是否未重置 bid_log 或重复计行"
else
    echo "判定: 有 ${DROPPED} 条明细未落库——队列满丢弃属预期（见应用 WARN 日志）；"
    echo "      若为尾部未刷完，可加大第 3 参数（刷盘等待秒）后重查行数"
fi
