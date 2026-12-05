package com.rtb.service;

import com.rtb.common.TargetingMapper;
import com.rtb.dto.AdInfo;
import com.rtb.dto.BidRequest;
import com.rtb.dto.BidResult;
import com.rtb.entity.Ad;
import com.rtb.mapper.AdMapper;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * M2：真实候选检索；M3：胜者预算扣减。
 *
 * <p>过滤与排序已下推 SQL（{@link AdMapper#findCandidates}），这一层只做三件事：
 * 请求值 -> 定向值映射、实体 -> DTO 转换、计数与 topN 截断。
 *
 * <p>M3 语义：只尝试胜者扣预算，余额不足则本次不成交（fall-through 是 M4、
 * 兜底广告是 M5）。二价尚未引入：priceMode=0，payPrice=最高出价（一价）。
 */
@Service
public class BidService {

    /** topCandidates 最多返回条数，演示“为什么是它赢”足够 */
    private static final int TOP_N = 10;

    private final AdMapper adMapper;
    private final BudgetService budgetService;

    public BidService(AdMapper adMapper, BudgetService budgetService) {
        this.adMapper = adMapper;
        this.budgetService = budgetService;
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

        // SQL 已按 bid DESC, id ASC 排序，第一条即胜者
        Ad winner = candidates.get(0);

        // M3：只尝试胜者；naive/lua 由 rtb.budget.mode 分发（启动时读取）
        boolean deducted = budgetService.deduct(
                winner.getId(), winner.getDailyBudget(), winner.getBid());
        if (!deducted) {
            // M4 换下一候选，M5 兜底；M3 先如实返回空
            r.setHasAd(false);
            r.setWinner(null);
            r.setPayPrice(null);
            return r;
        }

        r.setHasAd(true);
        r.setWinner(toAdInfo(winner));
        r.setPayPrice(winner.getBid());
        return r;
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
