package dev.codecircle.core.ranked;

import dev.codecircle.core.battle.BattleEvents.MatchFinished;
import dev.codecircle.core.codeforces.link.CfAccountRepository;
import dev.codecircle.core.events.KafkaEvents;
import dev.codecircle.core.events.Topics;
import dev.codecircle.core.room.Room;
import dev.codecircle.core.room.RoomEvents;
import dev.codecircle.core.room.RoomRepository;
import dev.codecircle.core.room.RoomService;
import dev.codecircle.core.user.User;
import dev.codecircle.core.user.UserRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.Limit;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@RestController
public class RankedController {

    private final MatchmakingService matchmaking;
    private final Leaderboard leaderboard;
    private final RatingChangeRepository changes;
    private final RoomRepository rooms;
    private final UserRepository users;

    public RankedController(MatchmakingService matchmaking, Leaderboard leaderboard, RatingChangeRepository changes,
                            RoomRepository rooms, UserRepository users) {
        this.matchmaking = matchmaking;
        this.leaderboard = leaderboard;
        this.changes = changes;
        this.rooms = rooms;
        this.users = users;
    }

    @PostMapping("/api/matchmaking/queue")
    public MatchmakingService.Status join(@AuthenticationPrincipal Jwt jwt) {
        return matchmaking.join(userId(jwt));
    }

    @DeleteMapping("/api/matchmaking/queue")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void leave(@AuthenticationPrincipal Jwt jwt) {
        matchmaking.leave(userId(jwt));
    }

    @GetMapping("/api/matchmaking/status")
    public MatchmakingService.Status status(@AuthenticationPrincipal Jwt jwt) {
        return matchmaking.status(userId(jwt));
    }

    @PostMapping("/api/matchmaking/ack")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void acknowledge(@AuthenticationPrincipal Jwt jwt) {
        matchmaking.acknowledge(userId(jwt));
    }

    @GetMapping("/api/leaderboard")
    public Leaderboard.Page leaderboard(@AuthenticationPrincipal Jwt jwt,
                                        @RequestParam(defaultValue = "0") int offset,
                                        @RequestParam(defaultValue = "50") int limit) {
        return leaderboard.page(offset, limit, userId(jwt));
    }

    public record MatchView(String roomCode, RatingChange.Result result, int ratingBefore, int ratingAfter,
                            String opponent, Instant at) {}

    @GetMapping("/api/me/matches")
    public List<MatchView> matches(@AuthenticationPrincipal Jwt jwt) {
        List<RatingChange> recent = changes.findByKeyUserIdOrderByCreatedAtDesc(userId(jwt), Limit.of(20));
        Set<UUID> opponentIds = new HashSet<>();
        recent.forEach(c -> { if (c.getOpponentId() != null) opponentIds.add(c.getOpponentId()); });
        Map<UUID, String> names = users.findAllById(opponentIds).stream()
                .collect(Collectors.toMap(User::getId, User::getUsername));
        Map<UUID, String> codes = rooms.findAllById(recent.stream().map(RatingChange::getRoomId).toList()).stream()
                .collect(Collectors.toMap(Room::getId, Room::getCode));
        return recent.stream().map(c -> new MatchView(codes.get(c.getRoomId()), c.getResult(), c.getRatingBefore(),
                c.getRatingAfter(), names.get(c.getOpponentId()), c.getCreatedAt())).toList();
    }

    private static UUID userId(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }

    @Component
    static class Jobs {
        private final MatchmakingService matchmaking;
        private final RatingService ratings;
        private final KafkaEvents events;

        Jobs(MatchmakingService matchmaking, RatingService ratings, KafkaEvents events) {
            this.matchmaking = matchmaking;
            this.ratings = ratings;
            this.events = events;
        }

        @Scheduled(fixedDelayString = "PT1S")
        void match() {
            matchmaking.matchOnce();
        }

        @KafkaListener(topics = Topics.MATCH_FINISHED, groupId = "ratings")
        void onMatchFinished(String payload) {
            ratings.apply(events.read(payload, MatchFinished.class));
        }
    }

    @Configuration
    static class Wiring {
        @Bean
        MatchmakingService matchmakingService(StringRedisTemplate redis, UserRepository users,
                                              CfAccountRepository cfAccounts, RoomService rooms) {
            return new MatchmakingService(redis, users, cfAccounts, rooms, Clock.systemUTC());
        }

        @Bean
        RatingService ratingService(RoomRepository rooms, UserRepository users, RatingChangeRepository changes,
                                    Leaderboard leaderboard, RoomService roomService, RoomEvents roomEvents,
                                    PlatformTransactionManager txManager) {
            return new RatingService(rooms, users, changes, leaderboard, roomService, roomEvents,
                    new TransactionTemplate(txManager), Clock.systemUTC());
        }
    }
}
