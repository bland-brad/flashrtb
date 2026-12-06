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

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * M6 消费组 hourly-preagg：按 (stat_hour, ad_id) 累加曝光与消耗。
 * 幂等与 ack 策略同 billing-recon：去重表 + 事务提交后 ack。
 */
@Component
public class HourlyPreaggConsumer {

    private static final Logger log = LoggerFactory.getLogger(HourlyPreaggConsumer.class);
    private static final String GROUP = "hourly-preagg";
    private static final DateTimeFormatter HOUR_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:00");

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate txTemplate;

    public HourlyPreaggConsumer(JdbcTemplate jdbc, ObjectMapper objectMapper,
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
                String hour = LocalDateTime.ofInstant(
                                Instant.ofEpochMilli(e.getTs()), ZoneId.systemDefault())
                        .format(HOUR_FMT);
                BigDecimal spend = e.getPayPrice() == null ? BigDecimal.ZERO : e.getPayPrice();
                jdbc.update("INSERT INTO bid_stat_hourly(stat_hour, ad_id, impressions, spend) "
                                + "VALUES(?,?,1,?) ON DUPLICATE KEY UPDATE "
                                + "impressions=impressions+1, spend=spend+VALUES(spend)",
                        hour, e.getAdId(), spend);
            });
            ack.acknowledge();
        } catch (Exception ex) {
            log.error("hourly-preagg 处理失败（未 ack，将重投）eventId={}: {}",
                    e.getEventId(), ex.getMessage());
            throw ex instanceof RuntimeException re ? re : new RuntimeException(ex);
        }
    }

    private BidEvent parse(String payload) {
        try {
            return objectMapper.readValue(payload, BidEvent.class);
        } catch (Exception ex) {
            log.error("hourly-preagg 事件解析失败（跳过并 ack）: {}", ex.getMessage());
            return null;
        }
    }
}
