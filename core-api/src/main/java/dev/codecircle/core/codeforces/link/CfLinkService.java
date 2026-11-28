package dev.codecircle.core.codeforces.link;

import dev.codecircle.core.codeforces.CfModels.CfSubmission;
import dev.codecircle.core.codeforces.CfModels.CfUser;
import dev.codecircle.core.codeforces.CodeforcesClient;
import dev.codecircle.core.codeforces.CodeforcesException;
import dev.codecircle.core.codeforces.link.PendingVerificationStore.Pending;
import dev.codecircle.core.common.ApiException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Proves a user owns a Codeforces handle: they must submit a compilation error to a
 * fixed problem within a time window, which only the account owner can do.
 */
public class CfLinkService {

    static final int VERIFY_CONTEST = 4;
    static final String VERIFY_INDEX = "A";
    static final Duration WINDOW = Duration.ofMinutes(10);
    /** Codeforces' clock and ours may disagree by a few seconds. */
    static final Duration CLOCK_SKEW = Duration.ofSeconds(5);

    private static final Pattern HANDLE = Pattern.compile("^[A-Za-z0-9_.\\-]{3,24}$");

    private final CodeforcesClient codeforces;
    private final CfAccountRepository accounts;
    private final PendingVerificationStore pending;
    private final Clock clock;

    public CfLinkService(CodeforcesClient codeforces, CfAccountRepository accounts,
                         PendingVerificationStore pending, Clock clock) {
        this.codeforces = codeforces;
        this.accounts = accounts;
        this.pending = pending;
        this.clock = clock;
    }

    public record Challenge(String handle, String problemUrl, String instructions, Instant deadline) {}

    public Challenge start(UUID userId, String rawHandle) {
        String handle = rawHandle == null ? "" : rawHandle.trim();
        if (!HANDLE.matcher(handle).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_handle", "That doesn't look like a Codeforces handle");
        }
        if (accounts.existsById(userId)) {
            throw new ApiException(HttpStatus.CONFLICT, "already_linked", "Unlink your current handle first");
        }
        if (accounts.handleLinked(handle)) {
            throw new ApiException(HttpStatus.CONFLICT, "handle_taken", "That handle is linked to another account");
        }
        CfUser user = cf(() -> codeforces.userInfo(handle))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "handle_not_found", "No Codeforces user with that handle"));

        Instant now = clock.instant();
        // Use Codeforces' spelling of the handle (handles are case-insensitive there).
        pending.put(userId, new Pending(user.handle(), now), WINDOW);
        return new Challenge(
                user.handle(),
                "https://codeforces.com/problemset/problem/" + VERIFY_CONTEST + "/" + VERIFY_INDEX,
                "Submit any code that fails to compile to this problem, then press Verify.",
                now.plus(WINDOW));
    }

    public CfAccount confirm(UUID userId) {
        Pending p = pending.get(userId).orElseThrow(() ->
                new ApiException(HttpStatus.CONFLICT, "no_pending_verification", "Start linking again; the 10 minute window has passed"));

        List<CfSubmission> recent = cf(() -> codeforces.userStatus(p.handle(), 10));
        long notBefore = p.startedAt().minus(CLOCK_SKEW).getEpochSecond();
        boolean proven = recent.stream().anyMatch(s ->
                s.creationTimeSeconds() >= notBefore
                        && "COMPILATION_ERROR".equals(s.verdict())
                        && s.problem() != null
                        && Integer.valueOf(VERIFY_CONTEST).equals(s.problem().contestId())
                        && VERIFY_INDEX.equals(s.problem().index())
                        && s.isBy(p.handle()));
        if (!proven) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "not_verified_yet",
                    "No new compilation error on problem 4A yet. It can take a few seconds to show up.");
        }

        Integer rating = cf(() -> codeforces.userInfo(p.handle())).map(CfUser::rating).orElse(null);
        CfAccount account = new CfAccount(userId, p.handle(), rating, clock.instant());
        try {
            accounts.saveAndFlush(account);
        } catch (DataIntegrityViolationException e) {
            throw new ApiException(HttpStatus.CONFLICT, "handle_taken", "That handle was just linked to another account");
        }
        pending.remove(userId);
        return account;
    }

    public void unlink(UUID userId) {
        accounts.deleteById(userId);
    }

    private static <T> T cf(java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (CodeforcesException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "codeforces_unavailable",
                    "Codeforces isn't responding right now. Try again in a minute.");
        }
    }
}
