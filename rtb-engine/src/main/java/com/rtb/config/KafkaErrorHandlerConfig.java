package com.rtb.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/**
 * M6 消费端错误处理策略。
 *
 * <p>默认错误处理器是「有限次立即重试后恢复（跳过）」：MySQL 短时故障就可能让事件被跳过。
 * 这里改为固定退避重试：每 2s 重试一次、最多 30 次（约 60s 的故障容忍窗口）；
 * 重试耗尽后记录完整定位信息并跳过（ackAfterHandle=true，提交位点），避免毒消息卡死分区。
 *
 * <p>权衡：关键计费事件理论上应无限重试或进死信主题；本项目用有限窗口 + 可查日志，
 * 生产可换 DLT/重试主题方案。
 */
@Configuration
public class KafkaErrorHandlerConfig {

    private static final Logger log = LoggerFactory.getLogger(KafkaErrorHandlerConfig.class);

    @Bean
    public DefaultErrorHandler kafkaErrorHandler() {
        DefaultErrorHandler handler = new DefaultErrorHandler(
                (record, ex) -> log.error("消费重试耗尽，跳过记录 topic={} partition={} offset={} key={}: {}",
                        record.topic(), record.partition(), record.offset(), record.key(),
                        ex.getMessage()),
                new FixedBackOff(2000L, 30L));
        // 默认即 true：恢复后提交位点，避免同一条毒消息反复重投
        handler.setAckAfterHandle(true);
        return handler;
    }
}
