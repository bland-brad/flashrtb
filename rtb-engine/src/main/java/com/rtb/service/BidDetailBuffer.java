package com.rtb.service;

import com.rtb.entity.BidLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * M7 · 竞价明细异步落库缓冲。
 *
 * <p><b>职责</b>：承接主链路在 return 前 enqueue 的 {@link BidLog}，
 * 由一条常驻后台线程攒批（{@code batch-size} 条或 {@code flush-ms} 毫秒，先到先刷）后
 * 批量 INSERT 进 bid_log。主链路只付一次 offer（µs 级），写库延迟由后台线程吸收。
 *
 * <p><b>为什么可丢</b>：明细只用于统计与排查，丢几条没有对账/资金后果；
 * 计费事件（M6，Kafka）才有资金后果，必须可靠投递。两级数据走两条管道。
 *
 * <p><b>队列满</b>：有界队列 {@code offer()} 失败 = 直接丢弃 + 计数 + 采样日志，
 * 绝不用 put() 阻塞——否则 DB 压力会反向传导到 Tomcat 线程池，拖垮整站。
 */
@Component
public class BidDetailBuffer implements InitializingBean, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(BidDetailBuffer.class);

    private static final String SQL =
            "INSERT INTO bid_log (request_id, ad_id, advertiser_id, slot_code, region, age, gender, "
                    + "candidate_cnt, match_cnt, has_ad, win_bid, pay_price, "
                    + "cost_ms, candidate_cost, bill_cost, bid_at) "
                    + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";

    private final JdbcTemplate jdbc;
    private final int queueCap;
    private final int batchSize;
    private final long flushMs;
    /** true = 同步单条 INSERT（复现 M1 基线），仅用于 A/B 测量 */
    private final boolean syncInsert;

    private final ArrayBlockingQueue<BidLog> queue;
    private final AtomicLong flushed = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();

    private Thread flusher;
    private volatile boolean running = true;

    public BidDetailBuffer(JdbcTemplate jdbc,
                           @Value("${rtb.detail.queue-cap:10000}") int queueCap,
                           @Value("${rtb.detail.batch-size:500}") int batchSize,
                           @Value("${rtb.detail.flush-ms:200}") long flushMs,
                           @Value("${rtb.detail.sync-insert:false}") boolean syncInsert) {
        this.jdbc = jdbc;
        this.queueCap = queueCap;
        this.batchSize = batchSize;
        this.flushMs = flushMs;
        this.syncInsert = syncInsert;
        this.queue = new ArrayBlockingQueue<>(queueCap);
    }

    @Override
    public void afterPropertiesSet() {
        flusher = new Thread(this::loop, "bid-detail-flusher");
        flusher.setDaemon(true);        // 别让刷盘线程阻止 JVM 退出
        flusher.start();
        log.info("BidDetailBuffer 启动: queueCap={} batchSize={} flushMs={} syncInsert={}",
                queueCap, batchSize, flushMs, syncInsert);
    }

    @Override
    public void destroy() {
        running = false;
        flusher.interrupt();            // 唤醒 poll，让刷盘线程走退出路径
        try {
            flusher.join(3000);         // 等它把当前批 + 队列残余刷完；有上限，不无限拉长停服
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        drainRemaining();               // 兜底：join 超时后仍有残余则尽力刷（尽力而为）
    }

    /** 主链路入队入口：恒不阻塞、恒不抛异常。队列满 → 丢弃 + 采样日志。 */
    public void enqueue(BidLog detail) {
        if (syncInsert) {
            // A/B 基线：同步单条 INSERT，写入延迟直接计入主链路（即 M1 行为）
            try {
                jdbc.update(SQL, toParams(detail));
            } catch (Exception e) {
                log.warn("sync-insert 单条落 bid_log 失败（忽略）: {}", e.getMessage());
            }
            return;
        }
        if (!queue.offer(detail)) {
            long d = dropped.incrementAndGet();
            if (d % 1000 == 1) {        // 采样：队列满时每 1000 条只打一条，避免日志风暴
                log.warn("bid_log 队列已满(容量{})，丢弃明细，累计 dropped={}", queueCap, d);
            }
        }
    }

    /**
     * 刷盘线程主循环：攒批上限 + 停留预算（linger）。
     * 取到第一条后尽量凑满 batchSize，但自第一条起总停留不超过 flushMs，先到者触发刷盘。
     * 停留预算从第一条起算而非每条续期，否则低流量下明细会被无限拖延。
     */
    private void loop() {
        List<BidLog> batch = new ArrayList<>(batchSize);
        while (running) {
            try {
                BidLog first = queue.poll(flushMs, TimeUnit.MILLISECONDS);
                if (first == null) {
                    continue;                                   // 空闲
                }
                batch.add(first);
                queue.drainTo(batch, batchSize - batch.size()); // 先捞队列里现成的
                long deadline = System.nanoTime() + flushMs * 1_000_000L;
                while (batch.size() < batchSize) {              // 停留预算内继续等，凑满上限
                    long remain = deadline - System.nanoTime();
                    if (remain <= 0) {
                        break;
                    }
                    BidLog next = queue.poll(remain, TimeUnit.NANOSECONDS);
                    if (next == null) {
                        break;
                    }
                    batch.add(next);
                }
                flush(batch);
                batch.clear();
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                log.error("bid-detail-flusher 异常: {}", e.getMessage());
                batch.clear();                                  // 坏批次清掉，别卡后续批次
            }
        }
        // 退出路径：正在攒的半批 + 队列残余，尽力刷完
        if (!batch.isEmpty()) {
            flush(batch);
            batch.clear();
        }
        drainRemaining();
    }

    /** 把队列残余分批刷完（关闭时调用；平时刷盘循环里不会堆积到这里） */
    private void drainRemaining() {
        List<BidLog> batch = new ArrayList<>(batchSize);
        while (!queue.isEmpty()) {
            queue.drainTo(batch, batchSize);
            if (!batch.isEmpty()) {
                flush(batch);
                batch.clear();
            }
        }
    }

    /** 一批落库：失败整批丢弃（明细可丢），只记 error，绝不重试卡住后续批次 */
    private void flush(List<BidLog> batch) {
        if (batch.isEmpty()) {
            return;
        }
        int n = batch.size();
        List<Object[]> params = new ArrayList<>(n);
        for (BidLog d : batch) {
            params.add(toParams(d));
        }
        try {
            jdbc.batchUpdate(SQL, params);
            long total = flushed.addAndGet(n);
            if (log.isDebugEnabled()) {
                // 实验 2 观察刷盘次数：logging.level.com.rtb.service.BidDetailBuffer=DEBUG
                log.debug("bid_log 批量落库 {} 条（累计 flushed={}）", n, total);
            }
        } catch (Exception e) {
            log.error("批量落 bid_log 失败（丢弃本批 {} 条）: {}", n, e.getMessage());
        }
    }

    private static Object[] toParams(BidLog d) {
        return new Object[]{
                d.getRequestId(), d.getAdId(), d.getAdvertiserId(), d.getSlotCode(),
                d.getRegion(), d.getAge(), d.getGender(),
                d.getCandidateCnt(), d.getMatchCnt(), d.getHasAd(),
                d.getWinBid(), d.getPayPrice(),
                d.getCostMs(), d.getCandidateCost(), d.getBillCost(), d.getBidAt()
        };
    }
}
