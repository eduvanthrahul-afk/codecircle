package dev.codecircle.core.events;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.concurrent.CompletableFuture;

/** Publishes domain events to Kafka as JSON strings and parses them back. */
@Component
public class KafkaEvents {

    private static final Logger log = LoggerFactory.getLogger(KafkaEvents.class);

    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json;

    public KafkaEvents(KafkaTemplate<String, String> kafka, JsonMapper json) {
        this.kafka = kafka;
        this.json = json;
    }

    /** Completes once the broker has acknowledged the record (acks=all). */
    public CompletableFuture<Void> send(String topic, Object key, Object event) {
        CompletableFuture<?> sent;
        try {
            sent = kafka.send(topic, key.toString(), json.writeValueAsString(event));
        } catch (RuntimeException e) {
            sent = CompletableFuture.failedFuture(e); // e.g. broker unreachable for max.block.ms
        }
        return sent
                .whenComplete((ok, e) -> {
                    if (e != null) {
                        log.warn("Failed to publish to {} (key {})", topic, key, e);
                    }
                })
                .thenApply(ok -> null);
    }

    public <T> T read(String payload, Class<T> type) {
        return json.readValue(payload, type);
    }
}
