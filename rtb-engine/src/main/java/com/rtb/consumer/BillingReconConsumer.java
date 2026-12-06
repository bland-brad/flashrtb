package com.rtb.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rtb.dto.BidEvent;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * M6 消费组 billing-recon：计费对账。
 *
 * <p>幂等：先 INSERT IGNORE processed_event(event_id, grp)，影响行数 0 → 跳过；
 * 再写 billing_event（event_id 主键，ON DUPLICATE 兜底）。
 * 事务提交后再 ack——避免「位点已提交、业务未提交」的丢事件窗口。
 */
@Component
public class BillingReconConsumer {

    private static final Logger log = LoggerFactory.getLogger(BillingReconConsumer.class);
    private static final String GROUP = "billing-recon";

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate txTemplate;

    public BillingReconConsumer(JdbcTemplate jdbc, ObjectMapper objectMapper,
                                TransactionTemplate txTemplate) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.txTemplate = txTemplate;
    }

    @KafkaListener(groupId = GROUP, topics = "${rtb.kafka.topic:bid_event}")
    public void onEvent(ConsumerRecord<String, String> record, Acknowledgment ack) {
        BidEvent e = parse(record.value());
        if (e == null || e.getAdId() == null) {
            ack.acknowledge();          // 解析失败（毒消息）或空广告事件：跳过
            return;
        }
        try {
            txTemplate.executeWithoutResult(status -> {
                int inserted = jdbc.update(
                        "INSERT IGNORE INTO processed_event(event_id, grp) VALUES(?, ?)",
                        e.getEventId(), GROUP);
                if (inserted == 0) {
                    return;             // 本组已处理过 → 幂等跳过
                }
                jdbc.update("INSERT INTO billing_event(event_id, ad_id, advertiser_id, pay_price, ts) "
                                + "VALUES(?,?,?,?,?) "
                                + "ON DUPLICATE KEY UPDATE pay_price=VALUES(pay_price)",
                        e.getEventId(), e.getAdId(), e.getAdvertiserId(),
                        e.getPayPrice(), e.getTs());
            });
            ack.acknowledge();          // 事务已提交，再确认位点
        } catch (Exception ex) {
            log.error("billing-recon 处理失败（未 ack，将重投）eventId={}: {}",
                    e.getEventId(), ex.getMessage());
            throw ex instanceof RuntimeException re ? re : new RuntimeException(ex);
        }
    }

    private BidEvent parse(String payload) {
        try {
            return objectMapper.readValue(payload, BidEvent.class);
        } catch (Exception ex) {
            log.error("billing-recon 事件解析失败（跳过并 ack）: {}", ex.getMessage());
            return null;
        }
    }
}
