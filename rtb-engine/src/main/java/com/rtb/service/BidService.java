package com.rtb.service;

import com.rtb.common.TargetingMapper;
import com.rtb.dto.AdInfo;
import com.rtb.dto.BidRequest;
import com.rtb.dto.BidResult;
import com.rtb.entity.Ad;
import com.rtb.mapper.AdMapper;
import com.rtb.resilience.BreakerOpenException;
import com.rtb.resilience.CircuitBreaker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 竞价主链路：M2 候选检索 → M3 预算扣减 → M4 二价计费 + fall-through → M5 韧性收敛。
 *
 * <p>M5 语义：任何依赖故障都收敛到「有广告可返回」——
 * DB 失败/熔断、Redis 失败/熔断、全部预算不足、整链超期，出口全部是 buildFallback。
 * 余额不足（deduct 正常返回 false）不是故障，继续顺延下一候选。
 */
@Service
public class BidService {

    private static final Logger log = LoggerFactory.getLogger(BidService.class);

    /** topCandidates 最多返回条数，演示“为什么是它赢”足够 */
    private static final int TOP_N = 10;

    private final AdMapper adMapper;
    private final BudgetService budgetService;
    private final FallbackService fallbackService;
    private final CircuitBreaker dbBreaker;
    private final CircuitBreaker redisBreaker;
    private final BigDecimal minIncrement;
    private final long totalTimeoutMs;

    public BidService(AdMapper adMapper,
                      BudgetService budgetService,
                      FallbackService fallbackService,
                      @Qualifier("dbBreaker") CircuitBreaker dbBreaker,
                      @Qualifier("redisBreaker") CircuitBreaker redisBreaker,
                      @Value("${rtb.min-increment:0.01}") BigDecimal minIncrement,
                      @Value("${rtb.timeout.total-ms:1000}") long totalTimeoutMs) {
        this.adMapper = adMapper;
        this.budgetService = budgetService;
        this.fallbackService = fallbackService;
        this.dbBreaker = dbBreaker;
        this.redisBreaker = redisBreaker;
        this.minIncrement = minIncrement;
        this.totalTimeoutMs = totalTimeoutMs;
    }

    public BidResult bid(BidRequest req) {
        String requestId = UUID.randomUUID().toString().replace("-", "");
        // 整链预算用单调时钟，nanoTime 不受系统校时影响
        long deadline = System.nanoTime() + totalTimeoutMs * 1_000_000L;

        // 演示开关：不触达任何依赖，直接走兜底出口
        if (fallbackService.isForce()) {
            return buildFallback(requestId, null);
        }

        List<Ad> candidates;
        try {
            candidates = dbBreaker.call(() -> adMapper.findCandidates(
                    req.getRegion(),
                    TargetingMapper.toAgeBucket(req.getAge()),
                    TargetingMapper.toGender(req.getGender()),
                    req.getCategoryCode()));
        } catch (BreakerOpenException e) {
            log.warn("DB 熔断短路，走兜底: {}", e.toString());
            return buildFallback(requestId, null);
        } catch (RuntimeException e) {
            log.warn("DB 检索失败，走兜底: {}", e.toString());
            return buildFallback(requestId, null);
        }

        if (candidates.isEmpty()) {
            return buildFallback(requestId, candidates);
        }

        // SQL 已按 bid DESC, id ASC 排序：从第一名开始，扣不动就顺延下一候选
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
                return buildWinner(requestId, candidates, candidate, price);
            }
            // false = 余额不足（正常业务结果）→ 继续下一候选，M4 fall-through 语义不变
        }
        return buildFallback(requestId, candidates);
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
