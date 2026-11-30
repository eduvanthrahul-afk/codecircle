package dev.codecircle.core;

import dev.codecircle.core.profile.ProfileController;
import dev.codecircle.core.room.ProblemPicker;
import dev.codecircle.core.room.Room;
import dev.codecircle.core.room.RoomMember;
import dev.codecircle.core.room.RoomMemberRepository;
import dev.codecircle.core.room.RoomProblems;
import dev.codecircle.core.room.RoomRepository;
import dev.codecircle.core.battle.RoomSubmission;
import dev.codecircle.core.battle.RoomSubmissionRepository;
import dev.codecircle.core.social.FriendService;
import dev.codecircle.core.social.FriendService.Relation;
import dev.codecircle.core.social.SocialController;
import dev.codecircle.core.user.User;
import dev.codecircle.core.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The new SQL against a real Postgres: migration V9, tag filters, rounds, friends and profiles. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class FeaturesSqlTest {

    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired RoomRepository rooms;
    @Autowired RoomMemberRepository members;
    @Autowired RoomSubmissionRepository submissions;
    @Autowired RoomProblems roomProblems;
    @Autowired ProblemPicker picker;
    @Autowired FriendService friends;
    @Autowired SocialController social;
    @Autowired ProfileController profiles;

    private User user(String name) {
        return users.saveAndFlush(new User(name + UUID.randomUUID().toString().substring(0, 6),
                name + UUID.randomUUID() + "@x.dev", "hash"));
    }

    private static Jwt jwt(UUID id) {
        return Jwt.withTokenValue("t").header("alg", "none").subject(id.toString()).build();
    }

    @Test
    void pickerFiltersByAnyTagAndReturnsDistinctProblemsEasiestFirst() {
        jdbc.update("""
                insert into cf_problems (contest_id, problem_index, name, rating, tags) values
                  (90001, 'A', 'dp one', 1200, '{dp,math}'),
                  (90001, 'B', 'greedy one', 1300, '{greedy}'),
                  (90001, 'C', 'graph one', 1400, '{graphs}'),
                  (90001, 'D', 'data one', 1250, '{data structures}')
                on conflict do nothing""");

        List<ProblemPicker.Picked> picked = picker.pick(1200, 1300, List.of("dp", "data structures"), Set.of(), 2);
        assertThat(picked).extracting(ProblemPicker.Picked::key).containsExactly("90001A", "90001D");

        assertThat(picker.pick(1200, 1300, List.of("dp", "data structures"), Set.of("90001A"), 2)).isEmpty();
        assertThat(picker.find(90001, "C")).hasValueSatisfying(p -> assertThat(p.name()).isEqualTo("graph one"));
    }

    @Test
    void friendRequestsAcceptAndList() {
        User a = user("fa"), b = user("fb");
        assertThat(friends.request(a.getId(), b.getUsername().toUpperCase())).isEqualTo(Relation.OUTGOING);
        assertThat(friends.relation(b.getId(), a.getId())).isEqualTo(Relation.INCOMING);
        assertThat(friends.incomingCount(b.getId())).isEqualTo(1);

        assertThat(friends.request(b.getId(), a.getId())).isEqualTo(Relation.FRIENDS); // asking back accepts
        assertThat(friends.list(a.getId()).friends()).extracting(FriendService.UserBrief::userId).containsExactly(b.getId());
        assertThat(social.list(jwt(a.getId())).friends()).singleElement()
                .satisfies(f -> assertThat(f.activity()).isNull());

        assertThat(social.search(jwt(a.getId()), b.getUsername().substring(0, 4))).extracting(FriendService.UserBrief::userId)
                .contains(b.getId()).doesNotContain(a.getId());

        friends.remove(b.getId(), a.getId());
        assertThat(friends.relation(a.getId(), b.getId())).isEqualTo(Relation.NONE);
    }

    @Test
    void profileCountsBattlesSolvesAndTags() {
        jdbc.update("""
                insert into cf_problems (contest_id, problem_index, name, rating, tags) values
                  (90002, 'A', 'p a', 1200, '{dp}'), (90002, 'B', 'p b', 1400, '{dp,greedy}')
                on conflict do nothing""");
        User a = user("pa"), b = user("pb");
        Instant t = Instant.parse("2026-11-28T10:00:00Z");
        Room room = Room.battle("P" + UUID.randomUUID().toString().substring(0, 5).toUpperCase(), a.getId(),
                1200, 1400, 30, List.of("dp"), 2, true, t);
        var pa = new ProblemPicker.Picked(90002, "A", "p a", 1200);
        var pb = new ProblemPicker.Picked(90002, "B", "p b", 1400);
        room.start(pa, t);
        room.finish(a.getId(), t.plusSeconds(900));
        rooms.saveAndFlush(room);
        members.save(new RoomMember(room.getId(), a.getId(), t));
        members.save(new RoomMember(room.getId(), b.getId(), t));
        roomProblems.save(room.getId(), List.of(pa, pb));
        submissions.save(new RoomSubmission(9_000_001L, room.getId(), a.getId(), "OK", 10, t.plusSeconds(300), 0));
        submissions.save(new RoomSubmission(9_000_002L, room.getId(), b.getId(), "WRONG_ANSWER", 3, t.plusSeconds(400), 1));
        submissions.saveAndFlush(new RoomSubmission(9_000_003L, room.getId(), a.getId(), "OK", 20, t.plusSeconds(800), 1));

        assertThat(roomProblems.of(room.getId())).containsExactly(pa, pb);
        assertThat(rooms.findByCode(room.getCode())).hasValueSatisfying(r -> {
            assertThat(r.getTags()).containsExactly("dp");
            assertThat(r.getProblemCount()).isEqualTo(2);
        });

        ProfileController.Profile pA = profiles.profile(jwt(b.getId()), a.getUsername());
        assertThat(pA.record().battles()).isEqualTo(1);
        assertThat(pA.record().wins()).isEqualTo(1);
        assertThat(pA.solvedCount()).isEqualTo(2);
        assertThat(pA.solved()).extracting(ProfileController.SolvedRow::index).containsExactly("B", "A");
        assertThat(pA.topTags()).first().satisfies(tc -> {
            assertThat(tc.tag()).isEqualTo("dp");
            assertThat(tc.solved()).isEqualTo(2);
        });
        assertThat(pA.recent()).singleElement().satisfies(row -> {
            assertThat(row.result()).isEqualTo("WIN");
            assertThat(row.players()).isEqualTo(2);
            assertThat(row.problems()).isEqualTo(2);
        });
        assertThat(pA.relation()).isEqualTo(Relation.NONE);

        ProfileController.Profile pB = profiles.profile(jwt(b.getId()), b.getUsername());
        assertThat(pB.record().losses()).isEqualTo(1);
        assertThat(pB.solvedCount()).isZero();
        assertThat(pB.relation()).isEqualTo(Relation.SELF);
    }
}
