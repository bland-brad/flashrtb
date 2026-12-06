package com.rtb.service;

import com.rtb.common.TargetingMapper;
import com.rtb.dto.AdInfo;
import com.rtb.dto.BidEvent;
import com.rtb.dto.BidRequest;
import com.rtb.dto.BidResult;
import com.rtb.entity.Ad;
import com.rtb.entity.BidLog;
import com.rtb.mq.BidEventPublisher;
import com.rtb.resilience.BreakerGate;
import com.rtb.resilience.BreakerOpenException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 竞价主链路：M2 候选检索 → M3 预算扣减 → M4 二价计费 + fall-through → M5 韧性收敛 → M6 事件旁路。
 *
 * <p>M5 语义：任何依赖故障都收敛到「有广告可返回」——
 * DB 失败/熔断、Redis 失败/熔断、全部预算不足、整链超期，出口全部是 buildFallback。
 * 余额不足（deduct 正常返回 false）不是故障，继续顺延下一候选。
 *
 * <p>M6 语义：每个返回出口先发一条竞价事件（fire-and-forget），发送失败不影响竞价结果。
 *
 * <p>M7 语义：每个返回出口再入队一条竞价明细（本地有界队列，满了丢弃），
 * 主链路只付一次 offer 成本，明细构造/入队失败不影响竞价返回。
 *
 * <p>M8 语义：熔断从自写 CircuitBreaker 改为 BreakerGate 抽象，
 * impl=local 沿用 M5 实现做基线，impl=sentinel 走 Sentinel 慢调用比例熔断。
 */
@Service
public class BidService {

    private static final Logger log = LoggerFactory.getLogger(BidService.class);

    /** topCandidates 最多返回条数，演示“为什么是它赢”足够 */
    private static final int TOP_N = 10;

    private final CandidateCacheService candidateCacheService;
    private final BudgetService budgetService;
    private final FallbackService fallbackService;
    private final BidEventPublisher bidEventPublisher;
    private final BidDetailBuffer bidDetailBuffer;
    private final BreakerGate dbBreaker;
    private final BreakerGate redisBreaker;
    private final BigDecimal minIncrement;
    private final long totalTimeoutMs;

    public BidService(CandidateCacheService candidateCacheService,
                      BudgetService budgetService,
                      FallbackService fallbackService,
                      BidEventPublisher bidEventPublisher,
                      BidDetailBuffer bidDetailBuffer,
                      @Qualifier("dbBreaker") BreakerGate dbBreaker,
                      @Qualifier("redisBreaker") BreakerGate redisBreaker,
                      @Value("${rtb.min-increment:0.01}") BigDecimal minIncrement,
                      @Value("${rtb.timeout.total-ms:1000}") long totalTimeoutMs) {
        this.candidateCacheService = candidateCacheService;
        this.budgetService = budgetService;
        this.fallbackService = fallbackService;
        this.bidEventPublisher = bidEventPublisher;
        this.bidDetailBuffer = bidDetailBuffer;
        this.dbBreaker = dbBreaker;
        this.redisBreaker = redisBreaker;
        this.minIncrement = minIncrement;
        this.totalTimeoutMs = totalTimeoutMs;
        log.info("熔断实现: db={}, redis={}", dbBreaker.impl(), redisBreaker.impl());
    }

    public BidResult bid(BidRequest req) {
        long startNanos = System.nanoTime();
        Timing timing = new Timing(startNanos);
        String requestId = UUID.randomUUID().toString().replace("-", "");
        // 整链预算用单调时钟，nanoTime 不受系统校时影响
        long deadline = startNanos + totalTimeoutMs * 1_000_000L;

        // 演示开关：不触达任何依赖，直接走兜底出口
        if (fallbackService.isForce()) {
            return done(requestId, req, buildFallback(requestId, null), timing);
        }

        List<Ad> candidates;
        long candidateStart = System.nanoTime();
        try {
            candidates = dbBreaker.call(() -> candidateCacheService.findCandidates(
                    req.getRegion(),
                    TargetingMapper.toAgeBucket(req.getAge()),
                    TargetingMapper.toGender(req.getGender()),
                    req.getCategoryCode()));
            timing.candidateCostMs = msSince(candidateStart);
        } catch (BreakerOpenException e) {
            timing.candidateCostMs = msSince(candidateStart);
            log.warn("DB 熔断短路，走兜底: {}", e.toString());
            return done(requestId, req, buildFallback(requestId, null), timing);
        } catch (RuntimeException e) {
            timing.candidateCostMs = msSince(candidateStart);
            log.warn("DB 检索失败，走兜底: {}", e.toString());
            return done(requestId, req, buildFallback(requestId, null), timing);
        }

        if (candidates.isEmpty()) {
            return done(requestId, req, buildFallback(requestId, candidates), timing);
        }

        // SQL 已按 bid DESC, id ASC 排序：从第一名开始，扣不动就顺延下一候选
        timing.billStartNanos = System.nanoTime();
        for (int i = 0; i < candidates.size(); i++) {
            if (System.nanoTime() > deadline) {
                break;                 // 整链超期：不再开新的扣减尝试（单次时长由各层超时负责）
            }
            Ad candidate = candidates.get(i);
            BigDecimal price = calcPrice(candidates, i, minIncrement);
            boolean deducted;
            try {
                deducted = redisBreaker.call(() -> budgetService.deduct(
                        candidate.getId(), candidate.getDailyBudget(), price));
            } catch (BreakerOpenException e) {
                log.warn("Redis 熔断短路，走兜底: {}", e.toString());
                break;                 // 所有候选共用同一 Redis，换候选重试只会再叠一次超时
            } catch (RuntimeException e) {
                log.warn("Redis 扣减失败，走兜底: {}", e.toString());
                break;
            }
            if (deducted) {
                return done(requestId, req, buildWinner(requestId, candidates, candidate, price), timing);
            }
            // false = 余额不足（正常业务结果）→ 继续下一候选，M4 fall-through 语义不变
        }
        return done(requestId, req, buildFallback(requestId, candidates), timing);
    }

    /** M6/M7：统一出口先发竞价事件（Kafka 旁路），再把明细入本地队列，均不阻塞返回 */
    private BidResult done(String requestId, BidRequest req, BidResult result, Timing timing) {
        emit(requestId, req, result);
        enqueueDetail(requestId, req, result, timing);
        return result;
    }

    /** 构造竞价明细并入有界队列；任何异常只记日志，不影响主链路 */
    private void enqueueDetail(String requestId, BidRequest req, BidResult r, Timing timing) {
        try {
            long now = System.nanoTime();
            BidLog d = new BidLog();
            d.setRequestId(requestId);
            d.setAdId(r.getWinner() != null ? r.getWinner().getAdId() : null);
            d.setAdvertiserId(r.getWinner() != null ? r.getWinner().getAdvertiserId() : null);
            d.setSlotCode(req.getSlotCode());
            d.setRegion(req.getRegion());
            d.setAge(req.getAge());
            d.setGender(req.getGender());
            d.setCandidateCnt(r.getCandidateCnt());
            d.setMatchCnt(r.getMatchCnt());
            d.setHasAd(r.isHasAd() ? 1 : 0);
            d.setWinBid(r.getWinner() != null ? r.getWinner().getBid() : null);
            d.setPayPrice(r.getPayPrice());
            d.setCostMs(msSince(timing.startNanos, now));
            d.setCandidateCost(timing.candidateCostMs);
            // 未进入计费阶段（DB 失败/强制兜底）时 billStartNanos 为 -1，耗时记 0
            d.setBillCost(timing.billStartNanos < 0 ? 0 : msSince(timing.billStartNanos, now));
            d.setBidAt(LocalDateTime.now());
            bidDetailBuffer.enqueue(d);
        } catch (Exception ex) {
            log.warn("构造/入队竞价明细失败（忽略，不影响竞价返回）requestId={}: {}",
                    requestId, ex.getMessage());
        }
    }

    private static int msSince(long fromNanos) {
        return msSince(fromNanos, System.nanoTime());
    }

    private static int msSince(long fromNanos, long toNanos) {
        return (int) ((toNanos - fromNanos) / 1_000_000);
    }

    /** 一次竞价的阶段计时；billStartNanos < 0 表示未进入计费阶段 */
    private static final class Timing {
        private final long startNanos;
        private int candidateCostMs;
        private long billStartNanos = -1;

        private Timing(long startNanos) {
            this.startNanos = startNanos;
        }
    }

    /** 构造并发布一条竞价事件；任何异常只记日志，不影响主链路 */
    private void emit(String requestId, BidRequest req, BidResult r) {
        try {
            BidEvent e = new BidEvent();
            e.setEventId(UUID.randomUUID().toString().replace("-", ""));
            e.setRequestId(requestId);
            e.setTs(System.currentTimeMillis());
            e.setRegion(req.getRegion());
            if (r.getWinner() != null) {
                e.setAdId(r.getWinner().getAdId());
                e.setAdvertiserId(r.getWinner().getAdvertiserId());
                e.setWinBid(r.getWinner().getBid());
            }
            e.setPayPrice(r.getPayPrice());
            e.setFallback(r.isFallback());
            e.setHasAd(r.isHasAd());
            e.setPriceMode(r.getPriceMode());
            bidEventPublisher.publish(e);
        } catch (Exception ex) {
            log.warn("构造/发布竞价事件失败（忽略，不影响竞价返回）requestId={}: {}",
                    requestId, ex.getMessage());
        }
    }

    /**
     * 兜底出口：六个失败路径统一收敛到这里。
     * enabled=true 返回兜底广告（fallback=true、priceMode=2、不计费）；
     * enabled=false 复现 M4 旧行为（空广告），用于 A/B 对照统计空广告率。
     */
    private BidResult buildFallback(String requestId, List<Ad> candidates) {
        BidResult r = baseResult(requestId, candidates);
        if (!fallbackService.isEnabled()) {
            r.setHasAd(false);
            r.setFallback(false);
            r.setPriceMode(0);
            r.setWinner(null);
            r.setPayPrice(null);
            return r;
        }
        r.setHasAd(true);
        r.setFallback(true);
        r.setPriceMode(2);
        r.setWinner(toAdInfo(fallbackService.loadFallbackAd()));
        r.setPayPrice(null);           // 兜底不计费
        return r;
    }

    private BidResult buildWinner(String requestId, List<Ad> candidates, Ad winner, BigDecimal price) {
        BidResult r = baseResult(requestId, candidates);
        r.setHasAd(true);
        r.setFallback(false);
        r.setWinner(toAdInfo(winner));
        r.setPayPrice(price);
        r.setPriceMode(1);
        return r;
    }

    /** candidates 为 null 表示 DB 未成功检索，计数一律按 0/空列表返回 */
    private static BidResult baseResult(String requestId, List<Ad> candidates) {
        List<Ad> list = candidates == null ? List.of() : candidates;
        BidResult r = new BidResult();
        r.setRequestId(requestId);
        r.setCandidateCnt(list.size());
        r.setMatchCnt(list.size());
        r.setTopCandidates(toTop(list));
        return r;
    }

    /**
     * M4 二价定价：成交价 = min(自价, 次高 + 最小加价)。
     *
     * <p>次高取排序中 index+1 位的出价，与其预算是否足够无关；末位单候选时次高=自价。
     * min 封顶：并列或出价极接近时，次高+加价会越过自价，成交价不能高于出价。
     */
    static BigDecimal calcPrice(List<Ad> candidates, int index, BigDecimal minIncrement) {
        BigDecimal self = candidates.get(index).getBid();
        BigDecimal second = (index + 1 < candidates.size())
                ? candidates.get(index + 1).getBid()
                : self;
        return second.add(minIncrement).min(self);
    }

    private static List<AdInfo> toTop(List<Ad> candidates) {
        int n = Math.min(TOP_N, candidates.size());
        List<AdInfo> tops = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            tops.add(toAdInfo(candidates.get(i)));
        }
        return tops;
    }

    private static AdInfo toAdInfo(Ad ad) {
        AdInfo info = new AdInfo();
        info.setAdId(ad.getId());
        info.setAdvertiserId(ad.getAdvertiserId());
        info.setTitle(ad.getTitle());
        info.setCategoryCode(ad.getCategoryCode());
        info.setBid(ad.getBid());
        return info;
    }
}
