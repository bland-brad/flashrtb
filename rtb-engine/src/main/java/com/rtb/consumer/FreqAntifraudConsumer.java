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
 * M6 消费组 freq-antifraud：按 ad_id 累计曝光频次（反作弊维度简化为广告级）。
 * 幂等与 ack 策略同 billing-recon。
 */
@Component
public class FreqAntifraudConsumer {

    private static final Logger log = LoggerFactory.getLogger(FreqAntifraudConsumer.class);
    private static final String GROUP = "freq-antifraud";

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate txTemplate;

    public FreqAntifraudConsumer(JdbcTemplate jdbc, ObjectMapper objectMapper,
                                 TransactionTemplate txTemplate) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.txTemplate = txTemplate;
    }

    @KafkaListener(groupId = GROUP, topics = "${rtb.kafka.topic:bid_event}")
    public void onEvent(ConsumerRecord<String, String> record, Acknowledgment ack) {
        BidEvent e = parse(record.value());
        if (e == null || e.getAdId() == null) {
            ack.acknowledge();
            return;
        }
        try {
            txTemplate.executeWithoutResult(status -> {
                int inserted = jdbc.update(
                        "INSERT IGNORE INTO processed_event(event_id, grp) VALUES(?, ?)",
                        e.getEventId(), GROUP);
                if (inserted == 0) {
                    return;
                }
                jdbc.update("INSERT INTO ad_freq(ad_id, cnt) VALUES(?, 1) "
                        + "ON DUPLICATE KEY UPDATE cnt=cnt+1", e.getAdId());
            });
            ack.acknowledge();
        } catch (Exception ex) {
            log.error("freq-antifraud 处理失败（未 ack，将重投）eventId={}: {}",
                    e.getEventId(), ex.getMessage());
            throw ex instanceof RuntimeException re ? re : new RuntimeException(ex);
        }
    }

    private BidEvent parse(String payload) {
        try {
            return objectMapper.readValue(payload, BidEvent.class);
        } catch (Exception ex) {
            log.error("freq-antifraud 事件解析失败（跳过并 ack）: {}", ex.getMessage());
            return null;
        }
    }
}
