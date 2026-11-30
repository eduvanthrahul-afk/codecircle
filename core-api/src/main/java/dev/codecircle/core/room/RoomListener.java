package dev.codecircle.core.room;

import dev.codecircle.core.codeforces.link.CfAccount;

import java.util.List;

/** Called by {@link RoomService} after each change has been committed. */
public interface RoomListener {

    /** @param view the room after the change, or null if it was closed */
    void roomChanged(String code, String type, RoomService.RoomView view);

    /** @param problems every problem of the round, easiest first */
    void battleStarted(Room room, List<ProblemPicker.Picked> problems, List<CfAccount> players);
}
