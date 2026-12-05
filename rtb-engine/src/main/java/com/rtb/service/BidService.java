package com.rtb.service;

import com.rtb.common.TargetingMapper;
import com.rtb.dto.AdInfo;
import com.rtb.dto.BidRequest;
import com.rtb.dto.BidResult;
import com.rtb.entity.Ad;
import com.rtb.mapper.AdMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * M2：真实候选检索；M3：胜者预算扣减；M4：二价计费 + fall-through。
 *
 * <p>过滤与排序已下推 SQL（{@link AdMapper#findCandidates}），这一层只做三件事：
 * 请求值 -> 定向值映射、实体 -> DTO 转换、计数与 topN 截断。
 *
 * <p>M4 语义：按排名逐个候选尝试扣款，成交价 = min(自价, 次高+最小加价)；
 * 扣不动就顺延下一个，全部扣不动则 hasAd=false（兜底广告是 M5）。
 */
@Service
public class BidService {

    /** topCandidates 最多返回条数，演示“为什么是它赢”足够 */
    private static final int TOP_N = 10;

    private final AdMapper adMapper;
    private final BudgetService budgetService;
    private final BigDecimal minIncrement;

    public BidService(AdMapper adMapper, BudgetService budgetService,
                      @Value("${rtb.min-increment:0.01}") BigDecimal minIncrement) {
        this.adMapper = adMapper;
        this.budgetService = budgetService;
        this.minIncrement = minIncrement;
    }

    public BidResult bid(BidRequest req) {
        List<Ad> candidates = adMapper.findCandidates(
                req.getRegion(),
                TargetingMapper.toAgeBucket(req.getAge()),
                TargetingMapper.toGender(req.getGender()),
                req.getCategoryCode());

        BidResult r = new BidResult();
        r.setRequestId(UUID.randomUUID().toString().replace("-", ""));
        r.setFallback(false);
        r.setPriceMode(0);
        r.setCandidateCnt(candidates.size());
        r.setMatchCnt(candidates.size());
        r.setTopCandidates(toTop(candidates));

        if (candidates.isEmpty()) {
            r.setHasAd(false);
            r.setWinner(null);
            r.setPayPrice(null);
            return r;
        }

        // SQL 已按 bid DESC, id ASC 排序：从第一名开始，扣不动就顺延下一候选
        for (int i = 0; i < candidates.size(); i++) {
            Ad candidate = candidates.get(i);
            BigDecimal price = calcPrice(candidates, i, minIncrement);
            // naive/lua 由 rtb.budget.mode 分发（启动时读取）
            boolean deducted = budgetService.deduct(
                    candidate.getId(), candidate.getDailyBudget(), price);
            if (deducted) {
                r.setHasAd(true);
                r.setWinner(toAdInfo(candidate));
                r.setPayPrice(price);
                r.setPriceMode(1);
                return r;
            }
        }

        // 全部候选都扣不动：本次不成交（兜底广告是 M5）
        r.setHasAd(false);
        r.setWinner(null);
        r.setPayPrice(null);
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

    private List<AdInfo> toTop(List<Ad> candidates) {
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
