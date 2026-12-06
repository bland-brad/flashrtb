package com.rtb.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** bid_log 行映射：一次竞价的请求画像 + 各阶段耗时 + 结果（可丢明细，异步落库）。 */
public class BidLog {

    private String requestId;
    private Long adId;
    private Integer advertiserId;
    private String slotCode;
    private String region;
    private Integer age;
    private Integer gender;
    private int candidateCnt;
    private int matchCnt;
    private int hasAd;
    private BigDecimal winBid;
    private BigDecimal payPrice;
    private int costMs;
    private int candidateCost;
    private int billCost;
    private LocalDateTime bidAt;

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }

    public Long getAdId() {
        return adId;
    }

    public void setAdId(Long adId) {
        this.adId = adId;
    }

    public Integer getAdvertiserId() {
        return advertiserId;
    }

    public void setAdvertiserId(Integer advertiserId) {
        this.advertiserId = advertiserId;
    }

    public String getSlotCode() {
        return slotCode;
    }

    public void setSlotCode(String slotCode) {
        this.slotCode = slotCode;
    }

    public String getRegion() {
        return region;
    }

    public void setRegion(String region) {
        this.region = region;
    }

    public Integer getAge() {
        return age;
    }

    public void setAge(Integer age) {
        this.age = age;
    }

    public Integer getGender() {
        return gender;
    }

    public void setGender(Integer gender) {
        this.gender = gender;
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

    public int getHasAd() {
        return hasAd;
    }

    public void setHasAd(int hasAd) {
        this.hasAd = hasAd;
    }

    public BigDecimal getWinBid() {
        return winBid;
    }

    public void setWinBid(BigDecimal winBid) {
        this.winBid = winBid;
    }

    public BigDecimal getPayPrice() {
        return payPrice;
    }

    public void setPayPrice(BigDecimal payPrice) {
        this.payPrice = payPrice;
    }

    public int getCostMs() {
        return costMs;
    }

    public void setCostMs(int costMs) {
        this.costMs = costMs;
    }

    public int getCandidateCost() {
        return candidateCost;
    }

    public void setCandidateCost(int candidateCost) {
        this.candidateCost = candidateCost;
    }

    public int getBillCost() {
        return billCost;
    }

    public void setBillCost(int billCost) {
        this.billCost = billCost;
    }

    public LocalDateTime getBidAt() {
        return bidAt;
    }

    public void setBidAt(LocalDateTime bidAt) {
        this.bidAt = bidAt;
    }
}
