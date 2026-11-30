package dev.codecircle.core.social;

import dev.codecircle.core.room.ProblemPicker;
import dev.codecircle.core.room.Room;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class SocialLogicTest {

    private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");

    @Test
    void presenceValuesRoundTrip() {
        assertThat(PresenceService.parse("battle|ABC234")).isEqualTo(new PresenceService.Presence("battle", "ABC234"));
        assertThat(PresenceService.parse("online|")).isEqualTo(new PresenceService.Presence("online", null));
        assertThat(PresenceService.parse(null)).isNull();
    }

    @Test
    void invitesParseAndSurviveNamesWithBars() {
        UUID from = UUID.randomUUID();
        var inv = InviteService.parse("ABC234", from + "|STUDY|" + NOW.toEpochMilli() + "|odd|name");
        assertThat(inv).isNotNull();
        assertThat(inv.fromId()).isEqualTo(from);
        assertThat(inv.kind()).isEqualTo(Room.Kind.STUDY);
        assertThat(inv.fromUsername()).isEqualTo("odd|name");
        assertThat(inv.sentAt()).isEqualTo(NOW);
        assertThat(InviteService.parse("ABC234", "garbage")).isNull();
    }

    @Test
    void onlyOpenFriendBattlesAndStudyRoomsTakeInvites() {
        UUID host = UUID.randomUUID();
        Room waiting = new Room("ABC234", host, 1200, 1600, 30, NOW);
        assertThat(InviteService.joinable(waiting)).isTrue();
        waiting.start(new ProblemPicker.Picked(1, "A", "a", 1200), NOW);
        assertThat(InviteService.joinable(waiting)).isFalse();
        assertThat(InviteService.joinable(Room.ranked("RNK234", host, 1200, 1400, 30, NOW))).isFalse();
        assertThat(InviteService.joinable(Room.study("STD234", host, NOW))).isTrue();
    }
}
