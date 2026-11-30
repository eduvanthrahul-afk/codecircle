package dev.codecircle.core.social;

import dev.codecircle.core.social.FriendService.Relation;
import dev.codecircle.core.social.FriendService.UserBrief;
import dev.codecircle.core.social.InviteService.Invite;
import dev.codecircle.core.social.PresenceService.Presence;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class SocialController {

    private final FriendService friends;
    private final PresenceService presence;
    private final InviteService invites;
    private final JdbcTemplate jdbc;

    public SocialController(FriendService friends, PresenceService presence, InviteService invites, JdbcTemplate jdbc) {
        this.friends = friends;
        this.presence = presence;
        this.invites = invites;
        this.jdbc = jdbc;
    }

    // ---- friends

    /** activity is null while offline; roomCode is set while they're in a battle or study room. */
    public record FriendView(UUID userId, String username, int rating, String activity, String roomCode) {}

    public record FriendsResponse(List<FriendView> friends, List<UserBrief> incoming, List<UserBrief> outgoing) {}

    public record AddRequest(@NotBlank @Size(max = 20) String username) {}

    public record RelationResponse(Relation relation) {}

    @GetMapping("/api/friends")
    public FriendsResponse list(@AuthenticationPrincipal Jwt jwt) {
        FriendService.FriendList list = friends.list(userId(jwt));
        Map<UUID, Presence> online = presence.of(list.friends().stream().map(UserBrief::userId).toList());
        List<FriendView> views = list.friends().stream().map(f -> {
            Presence p = online.get(f.userId());
            return new FriendView(f.userId(), f.username(), f.rating(),
                    p == null ? null : p.activity(), p == null ? null : p.roomCode());
        }).sorted((a, b) -> Boolean.compare(b.activity() != null, a.activity() != null)).toList();
        return new FriendsResponse(views, list.incoming(), list.outgoing());
    }

    @PostMapping("/api/friends")
    public RelationResponse add(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody AddRequest req) {
        return new RelationResponse(friends.request(userId(jwt), req.username()));
    }

    @PostMapping("/api/friends/{userId}")
    public RelationResponse addById(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID userId) {
        return new RelationResponse(friends.request(userId(jwt), userId));
    }

    @PostMapping("/api/friends/{userId}/accept")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void accept(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID userId) {
        friends.accept(userId(jwt), userId);
    }

    @DeleteMapping("/api/friends/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID userId) {
        friends.remove(userId(jwt), userId);
    }

    /** Username prefix search for adding friends. */
    @GetMapping("/api/friends/search")
    public List<UserBrief> search(@AuthenticationPrincipal Jwt jwt, @RequestParam String q) {
        String prefix = q == null ? "" : q.trim().toLowerCase();
        if (prefix.isEmpty() || prefix.length() > 20) return List.of();
        String like = prefix.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return jdbc.query("""
                        select id, username, rating from users
                        where lower(username) like ? and id <> ?
                        order by length(username), lower(username) limit 10""",
                (rs, i) -> new UserBrief(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3)),
                like, userId(jwt));
    }

    // ---- presence and invites

    public record HeartbeatRequest(String activity, String roomCode) {}

    public record HeartbeatResponse(List<Invite> invites, int friendRequests) {}

    public record InviteRequest(@NotNull UUID userId) {}

    /** The web app calls this every ~20 s while open. The answer carries anything new for the user. */
    @PostMapping("/api/presence")
    public HeartbeatResponse heartbeat(@AuthenticationPrincipal Jwt jwt, @RequestBody(required = false) HeartbeatRequest req) {
        UUID me = userId(jwt);
        presence.heartbeat(me, req == null ? null : req.activity(), req == null ? null : req.roomCode());
        return new HeartbeatResponse(invites.pending(me), friends.incomingCount(me));
    }

    @PostMapping("/api/rooms/{code}/invites")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void invite(@AuthenticationPrincipal Jwt jwt, @PathVariable String code, @Valid @RequestBody InviteRequest req) {
        invites.invite(userId(jwt), code, req.userId());
    }

    @DeleteMapping("/api/invites/{code}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void dismiss(@AuthenticationPrincipal Jwt jwt, @PathVariable String code) {
        invites.dismiss(userId(jwt), code);
    }

    private static UUID userId(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }
}
