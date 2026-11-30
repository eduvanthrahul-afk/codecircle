package dev.codecircle.core.profile;

import dev.codecircle.core.common.ApiException;
import dev.codecircle.core.social.FriendService;
import dev.codecircle.core.social.FriendService.Relation;
import dev.codecircle.core.user.User;
import dev.codecircle.core.user.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * A player's public profile: record, rating history, recent battles and the problems they
 * solved in battles. Every list is capped, so the page costs a handful of indexed queries.
 */
@RestController
public class ProfileController {

    static final int RECENT = 20, SOLVED = 60, HISTORY = 300, TOP_TAGS = 8;

    public record Record(int battles, int wins, int losses, int draws,
                         int rankedWins, int rankedLosses, int rankedDraws) {}

    public record RatingPoint(Instant at, int rating, String result) {}

    /** result from this player's side: WIN, LOSS or DRAW. ratingDelta only for ranked. */
    public record BattleRow(String roomCode, boolean ranked, String result, String winner, int players,
                            int problems, String problemName, Integer ratingDelta, Instant finishedAt) {}

    public record SolvedRow(int contestId, String index, String name, int rating, String roomCode, Instant at) {}

    public record TagCount(String tag, int solved) {}

    public record Profile(UUID userId, String username, int rating, int rankedGames, Instant joinedAt,
                          String cfHandle, Integer cfRating, Relation relation, Record record,
                          List<RatingPoint> ratingHistory, List<BattleRow> recent, int solvedCount,
                          List<SolvedRow> solved, List<TagCount> topTags) {}

    private final JdbcTemplate jdbc;
    private final UserRepository users;
    private final FriendService friends;

    public ProfileController(JdbcTemplate jdbc, UserRepository users, FriendService friends) {
        this.jdbc = jdbc;
        this.users = users;
        this.friends = friends;
    }

    @GetMapping("/api/users/{username}")
    public Profile profile(@AuthenticationPrincipal Jwt jwt, @PathVariable String username) {
        User u = users.findByUsernameIgnoreCase(username)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "user_not_found", "No player called " + username));
        UUID id = u.getId();

        record Cf(String handle, Integer rating) {}
        Cf cf = jdbc.query("select handle, cf_rating from cf_accounts where user_id = ?",
                (rs, i) -> new Cf(rs.getString(1), (Integer) rs.getObject(2)), id).stream().findFirst().orElse(null);

        Record record = jdbc.queryForObject("""
                select
                  count(*) filter (where r.kind = 'BATTLE'),
                  count(*) filter (where r.kind = 'BATTLE' and r.winner_id = m.user_id),
                  count(*) filter (where r.kind = 'BATTLE' and r.winner_id is not null and r.winner_id <> m.user_id),
                  count(*) filter (where r.kind = 'BATTLE' and r.winner_id is null),
                  (select count(*) from rating_changes where user_id = ? and result = 'WIN'),
                  (select count(*) from rating_changes where user_id = ? and result = 'LOSS'),
                  (select count(*) from rating_changes where user_id = ? and result = 'DRAW')
                from room_members m join rooms r on r.id = m.room_id
                where m.user_id = ? and r.status = 'FINISHED'""",
                (rs, i) -> new Record(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4),
                        rs.getInt(5), rs.getInt(6), rs.getInt(7)),
                id, id, id, id);

        List<RatingPoint> history = new ArrayList<>(jdbc.query("""
                        select created_at, rating_after, result from rating_changes
                        where user_id = ? order by created_at desc limit ?""",
                (rs, i) -> new RatingPoint(instant(rs.getTimestamp(1)), rs.getInt(2), rs.getString(3)),
                id, HISTORY));
        Collections.reverse(history);

        List<BattleRow> recent = jdbc.query("""
                        select r.code, r.ranked, r.winner_id, w.username,
                               (select count(*) from room_members x where x.room_id = r.id),
                               r.problem_count, r.problem_name,
                               rc.rating_after - rc.rating_before, r.finished_at
                        from room_members m
                        join rooms r on r.id = m.room_id
                        left join users w on w.id = r.winner_id
                        left join rating_changes rc on rc.room_id = r.id and rc.user_id = m.user_id
                        where m.user_id = ? and r.kind = 'BATTLE' and r.status = 'FINISHED'
                        order by r.finished_at desc nulls last limit ?""",
                (rs, i) -> {
                    UUID winner = rs.getObject(3, UUID.class);
                    String result = winner == null ? "DRAW" : winner.equals(id) ? "WIN" : "LOSS";
                    return new BattleRow(rs.getString(1), rs.getBoolean(2), result, rs.getString(4), rs.getInt(5),
                            rs.getInt(6), rs.getString(7), (Integer) rs.getObject(8), instant(rs.getTimestamp(9)));
                },
                id, RECENT);

        Integer solvedCount = jdbc.queryForObject("""
                select count(distinct (p.contest_id, p.problem_index))
                from room_submissions s
                join room_problems p on p.room_id = s.room_id and p.position = s.problem_position
                where s.user_id = ? and s.verdict = 'OK'""", Integer.class, id);

        List<SolvedRow> solved = jdbc.query("""
                        select distinct on (p.contest_id, p.problem_index)
                               p.contest_id, p.problem_index, p.name, p.rating, r.code, s.submitted_at
                        from room_submissions s
                        join room_problems p on p.room_id = s.room_id and p.position = s.problem_position
                        join rooms r on r.id = s.room_id
                        where s.user_id = ? and s.verdict = 'OK'
                        order by p.contest_id, p.problem_index, s.submitted_at""",
                (rs, i) -> new SolvedRow(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getInt(4),
                        rs.getString(5), instant(rs.getTimestamp(6))),
                id);
        solved = solved.stream().sorted((a, b) -> b.at().compareTo(a.at())).limit(SOLVED).toList();

        List<TagCount> topTags = jdbc.query("""
                        select tag, count(*) from (
                          select distinct p.contest_id, p.problem_index, unnest(c.tags) as tag
                          from room_submissions s
                          join room_problems p on p.room_id = s.room_id and p.position = s.problem_position
                          join cf_problems c on c.contest_id = p.contest_id and c.problem_index = p.problem_index
                          where s.user_id = ? and s.verdict = 'OK'
                        ) t group by tag order by count(*) desc, tag limit ?""",
                (rs, i) -> new TagCount(rs.getString(1), rs.getInt(2)), id, TOP_TAGS);

        UUID me = UUID.fromString(jwt.getSubject());
        return new Profile(id, u.getUsername(), u.getRating(), u.getRankedGames(), u.getCreatedAt(),
                cf == null ? null : cf.handle(), cf == null ? null : cf.rating(), friends.relation(me, id),
                record, history, recent, solvedCount == null ? 0 : solvedCount, solved, topTags);
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
