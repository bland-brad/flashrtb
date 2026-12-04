package com.rtb.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 竞价结果。字段语义先约定死，后续里程碑只改实现不改契约：
 * priceMode 0=一价 1=二价 2=兜底；M2 起 candidateCnt/matchCnt/topCandidates 变为真实计算。
 */
public class BidResult {

    private String requestId;
    private boolean hasAd;
    private boolean fallback;
    private AdInfo winner;
    private int priceMode;
    private BigDecimal payPrice;
    private int candidateCnt;
    private int matchCnt;
    private List<AdInfo> topCandidates;

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }

    public boolean isHasAd() {
        return hasAd;
    }

    public void setHasAd(boolean hasAd) {
        this.hasAd = hasAd;
    }

    public boolean isFallback() {
        return fallback;
    }

    public void setFallback(boolean fallback) {
        this.fallback = fallback;
    }

    public AdInfo getWinner() {
        return winner;
    }

    public void setWinner(AdInfo winner) {
        this.winner = winner;
    }

    public int getPriceMode() {
        return priceMode;
    }

    public void setPriceMode(int priceMode) {
        this.priceMode = priceMode;
    }

    public BigDecimal getPayPrice() {
        return payPrice;
    }

    public void setPayPrice(BigDecimal payPrice) {
        this.payPrice = payPrice;
    }

    public int getCandidateCnt() {
        return candidateCnt;
    }

    public void setCandidateCnt(int candidateCnt) {
        this.candidateCnt = candidateCnt;
    }

    public int getMatchCnt() {
        return matchCnt;
    }

    public void setMatchCnt(int matchCnt) {
        this.matchCnt = matchCnt;
    }

    public List<AdInfo> getTopCandidates() {
        return topCandidates;
    }

    public void setTopCandidates(List<AdInfo> topCandidates) {
        this.topCandidates = topCandidates;
    }
}
