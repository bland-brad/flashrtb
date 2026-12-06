package com.rtb.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/** M6：启动时由 KafkaAdmin 创建 bid_event 主题（3 分区，单节点副本因子 1）。 */
@Configuration
public class KafkaTopicConfig {

    @Bean
    public NewTopic bidEventTopic(@Value("${rtb.kafka.topic:bid_event}") String topic,
                                  @Value("${rtb.kafka.partitions:3}") int partitions) {
        return TopicBuilder.name(topic)
                .partitions(partitions)
                .replicas(1)          // 单节点 KRaft：副本因子只能是 1
                .build();
    }
}
