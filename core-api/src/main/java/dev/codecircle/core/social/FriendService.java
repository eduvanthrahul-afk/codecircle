package dev.codecircle.core.social;

import dev.codecircle.core.common.ApiException;
import dev.codecircle.core.user.User;
import dev.codecircle.core.user.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Friend requests and friendships: one row per pair, PENDING until the other side accepts.
 * Declining, cancelling and unfriending all delete the row.
 */
@Service
public class FriendService {

    public static final int MAX_FRIENDS = 300;

    public enum Relation { SELF, NONE, FRIENDS, OUTGOING, INCOMING }

    public record UserBrief(UUID userId, String username, int rating) {}

    public record FriendList(List<UserBrief> friends, List<UserBrief> incoming, List<UserBrief> outgoing) {}

    private final JdbcTemplate jdbc;
    private final UserRepository users;

    public FriendService(JdbcTemplate jdbc, UserRepository users) {
        this.jdbc = jdbc;
        this.users = users;
    }

    public Relation relation(UUID me, UUID other) {
        if (me.equals(other)) return Relation.SELF;
        List<Relation> found = jdbc.query("""
                        select requester_id, status from friendships
                        where (requester_id = ? and addressee_id = ?) or (requester_id = ? and addressee_id = ?)""",
                (rs, i) -> "ACCEPTED".equals(rs.getString(2)) ? Relation.FRIENDS
                        : me.equals(rs.getObject(1, UUID.class)) ? Relation.OUTGOING : Relation.INCOMING,
                me, other, other, me);
        return found.isEmpty() ? Relation.NONE : found.getFirst();
    }

    public boolean areFriends(UUID a, UUID b) {
        return relation(a, b) == Relation.FRIENDS;
    }

    /**
     * Sends a request, or accepts theirs if they already asked. Asking twice is harmless.
     * @return the relation afterwards
     */
    public Relation request(UUID me, String username) {
        User other = users.findByUsernameIgnoreCase(username == null ? "" : username.trim())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "user_not_found", "No player called " + username));
        return request(me, other.getId());
    }

    public Relation request(UUID me, UUID other) {
        Relation now = relation(me, other);
        switch (now) {
            case SELF -> throw new ApiException(HttpStatus.BAD_REQUEST, "self_friend", "You can't add yourself");
            case FRIENDS, OUTGOING -> { return now; }
            case INCOMING -> { accept(me, other); return Relation.FRIENDS; }
            case NONE -> { }
        }
        if (count(me) >= MAX_FRIENDS) {
            throw new ApiException(HttpStatus.CONFLICT, "too_many_friends",
                    "You have " + MAX_FRIENDS + " friends and requests. Remove some first.");
        }
        try {
            jdbc.update("insert into friendships (requester_id, addressee_id, status) values (?, ?, 'PENDING')", me, other);
            return Relation.OUTGOING;
        } catch (DataIntegrityViolationException e) {
            // They sent theirs at the same moment (pair index), or the user was just deleted.
            Relation after = relation(me, other);
            if (after == Relation.INCOMING) {
                accept(me, other);
                return Relation.FRIENDS;
            }
            if (after == Relation.NONE) {
                throw new ApiException(HttpStatus.NOT_FOUND, "user_not_found", "That player no longer exists");
            }
            return after;
        }
    }

    public void accept(UUID me, UUID requester) {
        int updated = jdbc.update("""
                update friendships set status = 'ACCEPTED'
                where requester_id = ? and addressee_id = ? and status = 'PENDING'""", requester, me);
        if (updated == 0 && relation(me, requester) != Relation.FRIENDS) {
            throw new ApiException(HttpStatus.NOT_FOUND, "no_request", "That friend request is gone");
        }
    }

    /** Decline, cancel or unfriend: whatever is between the two of us goes away. */
    public void remove(UUID me, UUID other) {
        jdbc.update("""
                delete from friendships
                where (requester_id = ? and addressee_id = ?) or (requester_id = ? and addressee_id = ?)""",
                me, other, other, me);
    }

    public FriendList list(UUID me) {
        List<UserBrief> friends = new ArrayList<>(), incoming = new ArrayList<>(), outgoing = new ArrayList<>();
        jdbc.query("""
                select f.requester_id, f.status, u.id, u.username, u.rating
                from friendships f
                join users u on u.id = case when f.requester_id = ? then f.addressee_id else f.requester_id end
                where f.requester_id = ? or f.addressee_id = ?
                order by lower(u.username)""",
                rs -> {
                    UserBrief u = new UserBrief(rs.getObject(3, UUID.class), rs.getString(4), rs.getInt(5));
                    if ("ACCEPTED".equals(rs.getString(2))) friends.add(u);
                    else if (me.equals(rs.getObject(1, UUID.class))) outgoing.add(u);
                    else incoming.add(u);
                },
                me, me, me);
        return new FriendList(friends, incoming, outgoing);
    }

    public int incomingCount(UUID me) {
        Integer n = jdbc.queryForObject(
                "select count(*) from friendships where addressee_id = ? and status = 'PENDING'", Integer.class, me);
        return n == null ? 0 : n;
    }

    private int count(UUID me) {
        Integer n = jdbc.queryForObject(
                "select count(*) from friendships where requester_id = ? or addressee_id = ?", Integer.class, me, me);
        return n == null ? 0 : n;
    }
}
