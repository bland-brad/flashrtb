package com.rtb.dto;

import java.math.BigDecimal;

/**
 * M6 竞价事件：每次 /bid 产生一条，经 Kafka 旁路投递给三个消费组。
 * 兜底事件 adId 为兜底广告 ID、payPrice 为 null、fallback=true；
 * 空广告事件（fallback.enabled=false 时）adId 为 null，消费端跳过。
 */
public class BidEvent {

    private String eventId;
    private String requestId;
    private long ts;
    private String region;
    private Long adId;
    private Integer advertiserId;
    private BigDecimal winBid;
    private BigDecimal payPrice;
    private Boolean fallback;
    private Boolean hasAd;
    private Integer priceMode;

    public String getEventId() {
        return eventId;
    }

    public void setEventId(String eventId) {
        this.eventId = eventId;
    }

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }

    public long getTs() {
        return ts;
    }

    public void setTs(long ts) {
        this.ts = ts;
    }

    public String getRegion() {
        return region;
    }

    public void setRegion(String region) {
        this.region = region;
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

    public Boolean getFallback() {
        return fallback;
    }

    public void setFallback(Boolean fallback) {
        this.fallback = fallback;
    }

    public Boolean getHasAd() {
        return hasAd;
    }

    public void setHasAd(Boolean hasAd) {
        this.hasAd = hasAd;
    }

    public Integer getPriceMode() {
        return priceMode;
    }

    public void setPriceMode(Integer priceMode) {
        this.priceMode = priceMode;
    }
}
