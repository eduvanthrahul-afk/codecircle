package dev.codecircle.judge;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;

/**
 * Declares the topics this worker uses, with the same settings as core-api. Creating an
 * existing topic is a no-op, so start order doesn't matter: without this, a worker that
 * starts first subscribes to a missing topic and only notices it minutes later.
 */
@Configuration
class KafkaTopics {

    @Bean
    KafkaAdmin.NewTopics judgeTopics(@Value("${KAFKA_REPLICAS:1}") int replicas) {
        return new KafkaAdmin.NewTopics(
                TopicBuilder.name(Messages.RUN_REQUESTED).partitions(6).replicas(replicas).build(),
                TopicBuilder.name(Messages.RUN_COMPLETED).partitions(6).replicas(replicas).build());
    }
}
