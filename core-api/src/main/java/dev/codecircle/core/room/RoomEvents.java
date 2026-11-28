package dev.codecircle.core.room;

/**
 * Pushes a live update to everyone watching a room, on every core-api instance.
 * Delivery is best effort: clients re-fetch the room when they reconnect.
 */
public interface RoomEvents {

    /**
     * @param type   what happened: joined, left, closed, started, verdict, finished
     * @param room   the room after the change, or null once it's closed
     * @param detail extra data for the type (a verdict carries the submission), or null
     */
    record RoomEvent(String type, RoomService.RoomView room, Object detail) {}

    void publish(String roomCode, RoomEvent event);
}
