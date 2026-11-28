package dev.codecircle.core.events;

import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

@Configuration
public class KafkaConfig {

    @Bean
    KafkaAdmin.NewTopics topics(@Value("${codecircle.kafka.replicas:1}") int replicas) {
        return new KafkaAdmin.NewTopics(
                TopicBuilder.name(Topics.CF_WATCH_REQUESTED).partitions(3).replicas(replicas).build(),
                TopicBuilder.name(Topics.CF_VERDICT_DETECTED).partitions(3).replicas(replicas).build(),
                TopicBuilder.name(Topics.MATCH_FINISHED).partitions(3).replicas(replicas).build(),
                // 6 partitions: up to 6 judge workers can run code in parallel.
                TopicBuilder.name(Topics.CODE_RUN_REQUESTED).partitions(6).replicas(replicas).build(),
                TopicBuilder.name(Topics.CODE_RUN_COMPLETED).partitions(6).replicas(replicas).build(),
                TopicBuilder.name(Topics.CODE_RUN_REQUESTED + Topics.DLQ_SUFFIX).partitions(1).replicas(replicas).build(),
                TopicBuilder.name(Topics.CODE_RUN_COMPLETED + Topics.DLQ_SUFFIX).partitions(1).replicas(replicas).build(),
                TopicBuilder.name(Topics.CF_WATCH_REQUESTED + Topics.DLQ_SUFFIX).partitions(1).replicas(replicas).build(),
                TopicBuilder.name(Topics.CF_VERDICT_DETECTED + Topics.DLQ_SUFFIX).partitions(1).replicas(replicas).build(),
                TopicBuilder.name(Topics.MATCH_FINISHED + Topics.DLQ_SUFFIX).partitions(1).replicas(replicas).build());
    }

    /**
     * Retries a failing record with exponential backoff (0.5 s, 1 s, 2 s), then parks it on
     * {@code <topic>.dlq} so one bad message can't block its partition forever.
     */
    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(template,
                (record, ex) -> new TopicPartition(record.topic() + Topics.DLQ_SUFFIX, -1));
        ExponentialBackOff backOff = new ExponentialBackOff(500, 2.0);
        backOff.setMaxAttempts(3);
        return new DefaultErrorHandler(recoverer, backOff);
    }
}
