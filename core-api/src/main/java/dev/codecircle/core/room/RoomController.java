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
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/rooms")
public class RoomController {

    private final RoomService rooms;

    public RoomController(RoomService rooms) {
        this.rooms = rooms;
    }

    /**
     * kind defaults to BATTLE; a STUDY room ignores everything else. Battle options default to
     * any tag, one problem and spectators allowed.
     */
    public record CreateRequest(Room.Kind kind, Integer minRating, Integer maxRating, Integer durationMinutes,
                                List<String> tags, Integer problemCount, Boolean allowSpectators) {}

    public record LockRequest(@NotNull Boolean locked) {}

    /** Either contestId + index (a specific problem) or random with a rating range. */
    public record ProblemRequest(Integer contestId, String index, Boolean random, Integer minRating,
                                 Integer maxRating, List<String> tags) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RoomService.RoomView create(@AuthenticationPrincipal Jwt jwt, @RequestBody CreateRequest req) {
        if (req.kind() == Room.Kind.STUDY) {
            return rooms.createStudy(userId(jwt));
        }
        if (req.minRating() == null || req.maxRating() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_rating_range", "minRating and maxRating are required");
        }
        return rooms.create(userId(jwt), new RoomService.BattleOptions(req.minRating(), req.maxRating(),
                req.durationMinutes() == null ? 30 : req.durationMinutes(),
                req.tags() == null ? List.of() : req.tags(),
                req.problemCount() == null ? 1 : req.problemCount(),
                req.allowSpectators() == null || req.allowSpectators()));
    }

    @PostMapping("/{code}/whiteboard-lock")
    public RoomService.RoomView lockWhiteboard(@AuthenticationPrincipal Jwt jwt, @PathVariable String code,
                                               @Valid @RequestBody LockRequest req) {
        return rooms.setWhiteboardLock(userId(jwt), code, req.locked());
    }

    @PostMapping("/{code}/problem")
    public RoomService.RoomView setProblem(@AuthenticationPrincipal Jwt jwt, @PathVariable String code,
                                           @RequestBody ProblemRequest req) {
        if (Boolean.TRUE.equals(req.random())) {
            return rooms.pickStudyProblem(userId(jwt), code,
                    req.minRating() == null ? 800 : req.minRating(), req.maxRating() == null ? 3500 : req.maxRating(),
                    req.tags());
        }
        if (req.contestId() == null || req.index() == null || req.index().isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_problem", "Give a problem like 1520A, or ask for a random one");
        }
        return rooms.setStudyProblem(userId(jwt), code, req.contestId(), req.index());
    }

    @DeleteMapping("/{code}/problem")
    public RoomService.RoomView clearProblem(@AuthenticationPrincipal Jwt jwt, @PathVariable String code) {
        return rooms.setStudyProblem(userId(jwt), code, null, null);
    }

    @GetMapping("/{code}")
    public RoomService.RoomView get(@AuthenticationPrincipal Jwt jwt, @PathVariable String code) {
        return rooms.view(code, userId(jwt));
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
                                RoomProblems problems, PlatformTransactionManager txManager, RoomListener listener) {
            return new RoomService(rooms, members, users, cfAccounts, solvedCache, picker, problems,
                    new RoomCodes(), new TransactionTemplate(txManager), Clock.systemUTC(), listener);
        }
    }
}
