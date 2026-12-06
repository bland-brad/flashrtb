package com.rtb.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rtb.dto.BidEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * M6 竞价事件发布者：fire-and-forget。
 *
 * <p>发送是异步的，回调里只记日志；任何异常都不允许影响主链路返回。
 * key 用 adId（同一广告事件落同一分区、保持顺序），adId 为空时退化为 requestId。
 */
@Component
public class BidEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(BidEventPublisher.class);

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final String topic;

    public BidEventPublisher(KafkaTemplate<String, String> kafkaTemplate,
                             ObjectMapper objectMapper,
                             @Value("${rtb.kafka.topic:bid_event}") String topic) {
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
        this.topic = topic;
    }

    public void publish(BidEvent event) {
        try {
            String key = event.getAdId() == null
                    ? event.getRequestId()
                    : String.valueOf(event.getAdId());
            String payload = objectMapper.writeValueAsString(event);
            kafkaTemplate.send(topic, key, payload).whenComplete((result, ex) -> {
                if (ex != null) {
                    log.warn("竞价事件发送失败 eventId={}: {}", event.getEventId(), ex.getMessage());
                }
            });
        } catch (Exception ex) {
            log.warn("竞价事件构造/发送失败（忽略，不影响主链路）eventId={}: {}",
                    event.getEventId(), ex.getMessage());
        }
    }
}
