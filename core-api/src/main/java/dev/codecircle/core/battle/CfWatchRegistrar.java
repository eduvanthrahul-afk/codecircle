package dev.codecircle.core.battle;

import dev.codecircle.core.battle.BattleEvents.WatchRequested;
import dev.codecircle.core.events.KafkaEvents;
import dev.codecircle.core.events.Topics;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Turns {@code cf.watch.requested} events into entries the poller watches. Adding twice is harmless. */
@Component
public class CfWatchRegistrar {

    private final CfWatchStore store;
    private final KafkaEvents events;

    public CfWatchRegistrar(CfWatchStore store, KafkaEvents events) {
        this.store = store;
        this.events = events;
    }

    @KafkaListener(topics = Topics.CF_WATCH_REQUESTED, groupId = "cf-poller")
    public void on(String payload) {
        store.add(events.read(payload, WatchRequested.class));
    }
}
