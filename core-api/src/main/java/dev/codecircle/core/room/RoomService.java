package dev.codecircle.core.room;

import dev.codecircle.core.codeforces.CfSolvedCache;
import dev.codecircle.core.codeforces.CodeforcesException;
import dev.codecircle.core.codeforces.link.CfAccount;
import dev.codecircle.core.codeforces.link.CfAccountRepository;
import dev.codecircle.core.common.ApiException;
import dev.codecircle.core.user.User;
import dev.codecircle.core.user.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.UUID;
import java.util.stream.Collectors;

public class RoomService {

    public static final int MAX_MEMBERS = 8;
    public static final int MIN_PLAYERS_TO_START = 2;
    static final int MIN_RATING = 800, MAX_RATING = 3500;
    static final int MIN_DURATION = 10, MAX_DURATION = 120;
    public static final int MAX_PROBLEMS = 5, MAX_TAGS = 5;
    private static final Pattern TAG = Pattern.compile("^[a-z0-9*][a-z0-9 *.-]{0,39}$");

    /** Friend battle settings. tags: a problem qualifies if it has any of them (empty: any problem). */
    public record BattleOptions(int minRating, int maxRating, int durationMinutes, List<String> tags,
                                int problemCount, boolean allowSpectators) {
        public static BattleOptions simple(int minRating, int maxRating, int durationMinutes) {
            return new BattleOptions(minRating, maxRating, durationMinutes, List.of(), 1, true);
        }
    }

    private final RoomRepository rooms;
    private final RoomMemberRepository members;
    private final UserRepository users;
    private final CfAccountRepository cfAccounts;
    private final CfSolvedCache solvedCache;
    private final ProblemPicker picker;
    private final RoomProblems problems;
    private final RoomCodes codes;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final RoomListener listener;

    public RoomService(RoomRepository rooms, RoomMemberRepository members, UserRepository users,
                       CfAccountRepository cfAccounts, CfSolvedCache solvedCache, ProblemPicker picker,
                       RoomProblems problems, RoomCodes codes, TransactionTemplate tx, Clock clock,
                       RoomListener listener) {
        this.problems = problems;
        this.listener = listener;
        this.rooms = rooms;
        this.members = members;
        this.users = users;
        this.cfAccounts = cfAccounts;
        this.solvedCache = solvedCache;
        this.picker = picker;
        this.codes = codes;
        this.tx = tx;
        this.clock = clock;
    }

    // ---- views ---------------------------------------------------------------------------

    public record MemberView(UUID userId, String username, String cfHandle, boolean host) {}

    public record RoomView(String code, Room.Status status, UUID hostId, int minRating, int maxRating,
                           int durationMinutes, List<MemberView> members, ProblemView problem,
                           Instant startedAt, Instant endsAt, UUID winnerId,
                           Room.Kind kind, boolean whiteboardLocked, boolean ranked,
                           List<ProblemView> problems, List<String> tags, int problemCount,
                           boolean allowSpectators) {}

    public static final int RANKED_DURATION_MINUTES = 30;

    /** rating is null for an unrated problem (study rooms only). */
    public record ProblemView(int contestId, String index, String name, Integer rating, String url) {
        static ProblemView of(ProblemPicker.Picked p) {
            return new ProblemView(p.contestId(), p.index(), p.name(), p.rating() == 0 ? null : p.rating(), p.url());
        }
    }

    public RoomView view(String code) {
        Room room = rooms.findByCode(RoomCodes.normalize(code)).orElseThrow(RoomService::notFound);
        return toView(room);
    }

    /**
     * The room as {@code viewer} may see it. Anyone can see a waiting room (to join it);
     * once it starts, non-members need the room to allow spectators.
     */
    public RoomView view(String code, UUID viewer) {
        Room room = rooms.findByCode(RoomCodes.normalize(code)).orElseThrow(RoomService::notFound);
        requireCanWatch(room, viewer);
        return toView(room);
    }

    public void requireCanWatch(Room room, UUID viewer) {
        if (room.getKind() == Room.Kind.BATTLE && room.getStatus() != Room.Status.WAITING
                && !room.isAllowSpectators() && !members.existsById(new RoomMember.Key(room.getId(), viewer))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "spectators_off", "This battle is players only");
        }
    }

    // ---- lifecycle -----------------------------------------------------------------------

    public RoomView create(UUID hostId, int minRating, int maxRating, int durationMinutes) {
        return create(hostId, BattleOptions.simple(minRating, maxRating, durationMinutes));
    }

    public RoomView create(UUID hostId, BattleOptions o) {
        if (o.minRating() < MIN_RATING || o.maxRating() > MAX_RATING || o.minRating() > o.maxRating()) {
            throw bad("invalid_rating_range", "Rating range must be within " + MIN_RATING + "-" + MAX_RATING);
        }
        if (o.durationMinutes() < MIN_DURATION || o.durationMinutes() > MAX_DURATION) {
            throw bad("invalid_duration", "Duration must be " + MIN_DURATION + "-" + MAX_DURATION + " minutes");
        }
        if (o.problemCount() < 1 || o.problemCount() > MAX_PROBLEMS) {
            throw bad("invalid_problem_count", "A round has 1-" + MAX_PROBLEMS + " problems");
        }
        List<String> tags = normalizeTags(o.tags());
        return tx.execute(status -> {
            Instant now = clock.instant();
            Room room = Room.battle(uniqueCode(), hostId, o.minRating(), o.maxRating(), o.durationMinutes(),
                    tags, o.problemCount(), o.allowSpectators(), now);
            rooms.save(room);
            members.save(new RoomMember(room.getId(), hostId, now));
            return toView(room);
        });
    }

    /** A study room: shared editor and whiteboard, no problem and no clock. */
    public RoomView createStudy(UUID hostId) {
        return tx.execute(status -> {
            Instant now = clock.instant();
            Room room = Room.study(uniqueCode(), hostId, now);
            rooms.save(room);
            members.save(new RoomMember(room.getId(), hostId, now));
            return toView(room);
        });
    }

    /**
     * Study rooms: set the problem everyone works on (any member may), or clear it with null.
     * The problem must be in the local copy of the Codeforces problem set.
     */
    public RoomView setStudyProblem(UUID userId, String code, Integer contestId, String index) {
        String normalized = RoomCodes.normalize(code);
        ProblemPicker.Picked problem = null;
        if (contestId != null) {
            String idx = index == null ? "" : index.trim().toUpperCase(Locale.ROOT);
            problem = picker.find(contestId, idx).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND,
                    "problem_not_found", "No Codeforces problem " + contestId + idx + " in our problem list"));
        }
        return applyStudyProblem(userId, normalized, problem);
    }

    /** Study rooms: a random problem in the range that no member has solved. */
    public RoomView pickStudyProblem(UUID userId, String code, int minRating, int maxRating, List<String> tags) {
        String normalized = RoomCodes.normalize(code);
        if (minRating < MIN_RATING || maxRating > MAX_RATING || minRating > maxRating) {
            throw bad("invalid_rating_range", "Rating range must be within " + MIN_RATING + "-" + MAX_RATING);
        }
        List<String> cleanTags = normalizeTags(tags);
        Room room = rooms.findByCode(normalized).orElseThrow(RoomService::notFound);
        requireStudyMember(room, userId);
        Set<String> solved = new HashSet<>();
        for (CfAccount a : cfAccounts.findAllById(memberIds(room.getId()))) {
            try {
                solved.addAll(solvedCache.solved(a.getHandle()));
            } catch (CodeforcesException e) {
                // Not worth failing a study pick over: worst case someone has seen it before.
            }
        }
        ProblemPicker.Picked problem = picker.pick(minRating, maxRating, cleanTags, solved, 1).stream()
                .findFirst().orElseThrow(() -> conflict("no_problem_available",
                        "No unsolved problem matches. Widen the range or drop a tag."));
        return applyStudyProblem(userId, normalized, problem);
    }

    private RoomView applyStudyProblem(UUID userId, String normalized, ProblemPicker.Picked problem) {
        Room room = tx.execute(status -> {
            Room r = rooms.lockByCode(normalized).orElseThrow(RoomService::notFound);
            requireStudyMember(r, userId);
            r.setStudyProblem(problem);
            return r;
        });
        RoomView view = toView(room);
        listener.roomChanged(normalized, "problem_set", view);
        return view;
    }

    private void requireStudyMember(Room room, UUID userId) {
        if (room.getKind() != Room.Kind.STUDY) {
            throw conflict("not_a_study_room", "Only study rooms pick problems this way");
        }
        if (!members.existsById(new RoomMember.Key(room.getId(), userId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "not_a_member", "Join the room first");
        }
    }

    static List<String> normalizeTags(List<String> tags) {
        if (tags == null) return List.of();
        List<String> out = tags.stream().filter(Objects::nonNull)
                .map(t -> t.trim().toLowerCase(Locale.ROOT)).filter(t -> !t.isEmpty()).distinct().toList();
        if (out.size() > MAX_TAGS) {
            throw bad("too_many_tags", "Pick at most " + MAX_TAGS + " tags");
        }
        for (String t : out) {
            if (!TAG.matcher(t).matches()) throw bad("invalid_tag", "Unknown tag: " + t);
        }
        return out;
    }

    /** Teaching mode: while locked, only the host can draw. The collab server enforces it. */
    public RoomView setWhiteboardLock(UUID userId, String code, boolean locked) {
        String normalized = RoomCodes.normalize(code);
        Room room = tx.execute(status -> {
            Room r = rooms.lockByCode(normalized).orElseThrow(RoomService::notFound);
            if (r.getKind() != Room.Kind.STUDY) {
                throw conflict("not_a_study_room", "Only study rooms have a whiteboard");
            }
            if (!r.getHostId().equals(userId)) {
                throw new ApiException(HttpStatus.FORBIDDEN, "not_host", "Only the host can lock the whiteboard");
            }
            r.lockWhiteboard(locked);
            return r;
        });
        RoomView view = toView(room);
        listener.roomChanged(normalized, "board_locked", view);
        return view;
    }

    public RoomView join(UUID userId, String code) {
        String normalized = RoomCodes.normalize(code);
        Room joined = tx.execute(status -> {
            Room room = rooms.lockByCode(normalized).orElseThrow(RoomService::notFound);
            if (members.existsById(new RoomMember.Key(room.getId(), userId))) {
                return null; // joining twice is harmless
            }
            if (room.isRanked()) {
                throw conflict("ranked_room", "Ranked matches are 1v1. Queue up from the lobby.");
            }
            if (room.getStatus() != Room.Status.WAITING) {
                throw conflict("room_not_open", "This battle has already started");
            }
            if (members.countByKeyRoomId(room.getId()) >= MAX_MEMBERS) {
                throw conflict("room_full", "This room is full (" + MAX_MEMBERS + " players)");
            }
            members.save(new RoomMember(room.getId(), userId, clock.instant()));
            return room;
        });
        if (joined == null) {
            return view(normalized);
        }
        RoomView view = toView(joined);
        listener.roomChanged(normalized, "joined", view);
        return view;
    }

    public void leave(UUID userId, String code) {
        String normalized = RoomCodes.normalize(code);
        Boolean closed = tx.execute(status -> {
            Room room = rooms.lockByCode(normalized).orElseThrow(RoomService::notFound);
            RoomMember.Key key = new RoomMember.Key(room.getId(), userId);
            if (!members.existsById(key)) {
                return null;
            }
            if (room.isRanked() && room.getStatus() == Room.Status.RUNNING) {
                throw conflict("ranked_in_progress",
                        "You can't leave a ranked match. It ends at the first Accepted or when time runs out.");
            }
            members.deleteById(key);
            List<RoomMember> remaining = members.findByKeyRoomIdOrderByJoinedAt(room.getId());
            if (remaining.isEmpty() && room.getStatus() == Room.Status.WAITING) {
                rooms.delete(room);
                return true;
            }
            if (!remaining.isEmpty() && room.getHostId().equals(userId)) {
                room.transferHost(remaining.getFirst().getUserId()); // longest-waiting member
            }
            return false;
        });
        if (closed == null) {
            return; // wasn't a member
        }
        if (closed) {
            listener.roomChanged(normalized, "closed", null);
        } else {
            listener.roomChanged(normalized, "left", view(normalized));
        }
    }

    /**
     * Picks a problem nobody in the room has solved and starts the clock.
     *
     * <p>The Codeforces lookups can take several seconds (rate limit), so they run
     * <em>before</em> the row lock. Inside the lock we check the room didn't change
     * in the meantime.
     */
    public RoomView start(UUID userId, String code) {
        return startInternal(RoomCodes.normalize(code), userId);
    }

    /**
     * The matchmaker's entry point: a ranked 1v1 room with both players, started right away.
     * If no problem can be picked (Codeforces down, nothing unsolved), the room is removed
     * and the error is rethrown so the caller can requeue the players.
     */
    public RoomView createRankedBattle(UUID first, UUID second, int minRating, int maxRating) {
        Room created = tx.execute(status -> {
            Instant now = clock.instant();
            Room room = Room.ranked(uniqueCode(), first, minRating, maxRating, RANKED_DURATION_MINUTES, now);
            rooms.save(room);
            members.save(new RoomMember(room.getId(), first, now));
            members.save(new RoomMember(room.getId(), second, now));
            return room;
        });
        try {
            return startInternal(created.getCode(), null);
        } catch (RuntimeException e) {
            tx.executeWithoutResult(status -> rooms.findById(created.getId()).ifPresent(rooms::delete));
            throw e;
        }
    }

    /** @param requiredHost the user pressing Start, or null when the system starts the room */
    private RoomView startInternal(String normalized, UUID requiredHost) {
        Room snapshot = rooms.findByCode(normalized).orElseThrow(RoomService::notFound);
        requireHostAndWaiting(snapshot, requiredHost);

        Set<UUID> memberIds = memberIds(snapshot.getId());
        if (memberIds.size() < MIN_PLAYERS_TO_START) {
            throw conflict("not_enough_players", "Need at least " + MIN_PLAYERS_TO_START + " players to start");
        }
        List<CfAccount> linked = cfAccounts.findAllById(memberIds);
        if (linked.size() != memberIds.size()) {
            throw conflict("handles_missing", "Every player must link a Codeforces handle first");
        }

        Set<String> solvedByAnyone = new HashSet<>();
        try {
            for (CfAccount a : linked) {
                solvedByAnyone.addAll(solvedCache.solved(a.getHandle()));
            }
        } catch (CodeforcesException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "codeforces_unavailable",
                    "Couldn't load solve history from Codeforces. Try again in a minute.");
        }
        List<ProblemPicker.Picked> picked = picker.pick(snapshot.getMinRating(), snapshot.getMaxRating(),
                snapshot.getTags(), solvedByAnyone, snapshot.getProblemCount());
        if (picked.isEmpty()) {
            throw conflict("no_problem_available", snapshot.getTags().isEmpty() && snapshot.getProblemCount() == 1
                    ? "Everyone has solved every problem in this range. Widen the rating range."
                    : "Not enough unsolved problems match. Widen the range, drop a tag or pick fewer problems.");
        }

        Room started = tx.execute(status -> {
            Room room = rooms.lockByCode(normalized).orElseThrow(RoomService::notFound);
            requireHostAndWaiting(room, requiredHost);
            if (!memberIds(room.getId()).equals(memberIds)) {
                throw conflict("members_changed", "Someone joined or left while starting. Press Start again.");
            }
            room.start(picked.getFirst(), clock.instant());
            problems.save(room.getId(), picked);
            return room;
        });
        listener.battleStarted(started, picked, linked);
        RoomView view = toView(started);
        listener.roomChanged(normalized, "started", view);
        return view;
    }

    // ---- helpers -------------------------------------------------------------------------

    private void requireHostAndWaiting(Room room, UUID userId) {
        if (room.getKind() == Room.Kind.STUDY) {
            throw conflict("study_room", "Study rooms don't start a battle");
        }
        if (userId != null && room.isRanked()) {
            throw conflict("ranked_room", "Ranked matches start on their own");
        }
        if (userId != null && !room.getHostId().equals(userId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "not_host", "Only the host can start the battle");
        }
        if (room.getStatus() != Room.Status.WAITING) {
            throw conflict("room_not_open", "This battle has already started");
        }
    }

    private Set<UUID> memberIds(UUID roomId) {
        return members.findByKeyRoomIdOrderByJoinedAt(roomId).stream()
                .map(RoomMember::getUserId).collect(Collectors.toSet());
    }

    private String uniqueCode() {
        for (int i = 0; i < 5; i++) {
            String c = codes.next();
            if (!rooms.existsByCode(c)) {
                return c;
            }
        }
        throw new IllegalStateException("Could not generate a unique room code");
    }

    public RoomView toView(Room room) {
        List<RoomMember> list = members.findByKeyRoomIdOrderByJoinedAt(room.getId());
        List<UUID> ids = list.stream().map(RoomMember::getUserId).toList();
        Map<UUID, String> names = users.findAllById(ids).stream()
                .collect(Collectors.toMap(User::getId, User::getUsername));
        Map<UUID, String> handles = cfAccounts.findAllById(ids).stream()
                .collect(Collectors.toMap(CfAccount::getUserId, CfAccount::getHandle));
        List<MemberView> memberViews = ids.stream()
                .map(id -> new MemberView(id, names.get(id), handles.get(id), id.equals(room.getHostId())))
                .toList();
        ProblemView problem = room.getProblemContestId() == null ? null : new ProblemView(
                room.getProblemContestId(), room.getProblemIndex(), room.getProblemName(),
                room.getProblemRating(),
                "https://codeforces.com/problemset/problem/" + room.getProblemContestId() + "/" + room.getProblemIndex());
        List<ProblemView> all = room.getKind() == Room.Kind.BATTLE && room.getStartedAt() != null
                ? problems.of(room.getId()).stream().map(ProblemView::of).toList()
                : List.of();
        if (all.isEmpty() && problem != null) {
            all = List.of(problem); // battles from before multi-problem rounds, and study rooms
        }
        return new RoomView(room.getCode(), room.getStatus(), room.getHostId(), room.getMinRating(),
                room.getMaxRating(), room.getDurationMinutes(), memberViews, problem,
                room.getStartedAt(), room.getEndsAt(), room.getWinnerId(),
                room.getKind(), room.isWhiteboardLocked(), room.isRanked(),
                all, room.getTags(), room.getProblemCount(), room.isAllowSpectators());
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "room_not_found", "No room with that code");
    }

    private static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }

    private static ApiException bad(String code, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message);
    }
}
