package com.rtb.service;

import com.rtb.entity.Ad;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * M4 定价纯函数单测：不起 Spring 容器，直接调 static calcPrice。
 *
 * <p>断言一律用 compareTo：BigDecimal.equals 受 scale 影响（1.0 不等于 1.00）。
 */
class BidServicePricingTest {

    private static final BigDecimal MIN_INC = new BigDecimal("0.01");

    @Test
    void singleCandidatePaysOwnBid() {
        // 单候选：次高=自己，min(1.00, 1.01)=1.00
        assertPrice("1.00", 0, List.of("1.00"));
    }

    @Test
    void normalCaseSecondPricePlusIncrement() {
        // 常规：min(1.00, 0.50+0.01)=0.51
        assertPrice("0.51", 0, List.of("1.00", "0.50"));
    }

    @Test
    void incrementCrossingBidIsCapped() {
        // 加价越界：min(1.00, 0.999+0.01)=1.00，封顶生效
        assertPrice("1.00", 0, List.of("1.00", "0.999"));
    }

    @Test
    void fallThroughIndexUsesNextCandidate() {
        // 顺延到 index=1 时次高仍取 index+1（0.30），不是被淘汰的 0.75
        assertPrice("0.31", 1, List.of("0.75", "0.50", "0.30"));
    }

    private static void assertPrice(String expected, int index, List<String> bids) {
        List<Ad> candidates = bids.stream().map(BidServicePricingTest::ad).toList();
        BigDecimal actual = BidService.calcPrice(candidates, index, MIN_INC);
        assertEquals(0, actual.compareTo(new BigDecimal(expected)),
                () -> "expected " + expected + " but was " + actual);
    }

    private static Ad ad(String bid) {
        Ad a = new Ad();
        a.setBid(new BigDecimal(bid));
        return a;
    }
}
