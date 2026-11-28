package dev.codecircle.core.battle;

import dev.codecircle.core.battle.BattleEvents.WatchRequested;
import dev.codecircle.core.codeforces.link.CfAccount;
import dev.codecircle.core.events.KafkaEvents;
import dev.codecircle.core.events.Topics;
import dev.codecircle.core.room.Room;
import dev.codecircle.core.room.RoomEvents;
import dev.codecircle.core.room.RoomEvents.RoomEvent;
import dev.codecircle.core.room.RoomListener;
import dev.codecircle.core.room.RoomService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Reacts to committed room changes: pushes live updates, and asks the poller to watch
 * a battle once it starts. Failures are logged rather than thrown, because the change
 * is already saved; a battle whose watch never arrives still ends when its clock runs out.
 */
@Component
public class BattleCoordinator implements RoomListener {

    private static final Logger log = LoggerFactory.getLogger(BattleCoordinator.class);

    private final RoomEvents roomEvents;
    private final KafkaEvents kafka;

    public BattleCoordinator(RoomEvents roomEvents, KafkaEvents kafka) {
        this.roomEvents = roomEvents;
        this.kafka = kafka;
    }

    @Override
    public void roomChanged(String code, String type, RoomService.RoomView view) {
        try {
            roomEvents.publish(code, new RoomEvent(type, view, null));
        } catch (RuntimeException e) {
            log.warn("Couldn't publish {} for room {}", type, code, e);
        }
    }

    @Override
    public void battleStarted(Room room, List<CfAccount> players) {
        WatchRequested watch = new WatchRequested(room.getId(), room.getCode(), room.getProblemContestId(),
                room.getProblemIndex(), players.stream().map(CfAccount::getHandle).toList(),
                room.getStartedAt(), room.getEndsAt());
        try {
            kafka.send(Topics.CF_WATCH_REQUESTED, room.getId(), watch);
        } catch (RuntimeException e) {
            log.error("Couldn't request a watch for room {}", room.getCode(), e);
        }
    }
}
