package dev.codecircle.core.room;

import dev.codecircle.core.codeforces.CfSolvedCache;
import dev.codecircle.core.codeforces.link.CfAccountRepository;
import dev.codecircle.core.common.ApiException;
import dev.codecircle.core.user.UserRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.util.UUID;

@RestController
@RequestMapping("/api/rooms")
public class RoomController {

    private final RoomService rooms;

    public RoomController(RoomService rooms) {
        this.rooms = rooms;
    }

    /** kind defaults to BATTLE; a STUDY room ignores the rating range and duration. */
    public record CreateRequest(Room.Kind kind, Integer minRating, Integer maxRating, Integer durationMinutes) {}

    public record LockRequest(@NotNull Boolean locked) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RoomService.RoomView create(@AuthenticationPrincipal Jwt jwt, @RequestBody CreateRequest req) {
        if (req.kind() == Room.Kind.STUDY) {
            return rooms.createStudy(userId(jwt));
        }
        if (req.minRating() == null || req.maxRating() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_rating_range", "minRating and maxRating are required");
        }
        int duration = req.durationMinutes() == null ? 30 : req.durationMinutes();
        return rooms.create(userId(jwt), req.minRating(), req.maxRating(), duration);
    }

    @PostMapping("/{code}/whiteboard-lock")
    public RoomService.RoomView lockWhiteboard(@AuthenticationPrincipal Jwt jwt, @PathVariable String code,
                                               @Valid @RequestBody LockRequest req) {
        return rooms.setWhiteboardLock(userId(jwt), code, req.locked());
    }

    @GetMapping("/{code}")
    public RoomService.RoomView get(@PathVariable String code) {
        return rooms.view(code);
    }

    @PostMapping("/{code}/join")
    public RoomService.RoomView join(@AuthenticationPrincipal Jwt jwt, @PathVariable String code) {
        return rooms.join(userId(jwt), code);
    }

    @PostMapping("/{code}/leave")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void leave(@AuthenticationPrincipal Jwt jwt, @PathVariable String code) {
        rooms.leave(userId(jwt), code);
    }

    @PostMapping("/{code}/start")
    public RoomService.RoomView start(@AuthenticationPrincipal Jwt jwt, @PathVariable String code) {
        return rooms.start(userId(jwt), code);
    }

    private static UUID userId(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }

    @Configuration
    static class Wiring {
        @Bean
        RoomService roomService(RoomRepository rooms, RoomMemberRepository members, UserRepository users,
                                CfAccountRepository cfAccounts, CfSolvedCache solvedCache, ProblemPicker picker,
                                PlatformTransactionManager txManager, RoomListener listener) {
            return new RoomService(rooms, members, users, cfAccounts, solvedCache, picker,
                    new RoomCodes(), new TransactionTemplate(txManager), Clock.systemUTC(), listener);
        }
    }
}
