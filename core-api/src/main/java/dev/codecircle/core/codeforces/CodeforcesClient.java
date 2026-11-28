package dev.codecircle.core.codeforces;

import dev.codecircle.core.codeforces.CfModels.CfProblemset;
import dev.codecircle.core.codeforces.CfModels.CfResponse;
import dev.codecircle.core.codeforces.CfModels.CfSubmission;
import dev.codecircle.core.codeforces.CfModels.CfUser;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * Thin, rate-limited wrapper over the public Codeforces API (https://codeforces.com/apiHelp).
 * Every call first takes a slot from the shared {@link CfRateLimiter}.
 */
public class CodeforcesClient {

    private final RestClient http;
    private final CfRateLimiter limiter;

    public CodeforcesClient(RestClient.Builder builder, String baseUrl, CfRateLimiter limiter) {
        this.http = builder.baseUrl(baseUrl).build();
        this.limiter = limiter;
    }

    /** Empty if no user has that handle. */
    public Optional<CfUser> userInfo(String handle) {
        CfResponse<List<CfUser>> res = call(
                uri -> uri.path("/user.info").queryParam("handles", handle).build(),
                new ParameterizedTypeReference<>() {});
        if (!res.ok()) {
            if (res.comment() != null && res.comment().contains("not found")) {
                return Optional.empty();
            }
            throw new CodeforcesException("user.info failed: " + res.comment());
        }
        return res.result().stream().findFirst();
    }

    /** The handle's most recent submissions, newest first. */
    public List<CfSubmission> userStatus(String handle, int count) {
        return unwrap("user.status", call(
                uri -> uri.path("/user.status").queryParam("handle", handle)
                        .queryParam("from", 1).queryParam("count", count).build(),
                new ParameterizedTypeReference<>() {}));
    }

    /** The latest submissions across all of Codeforces (at most 1000), newest first. */
    public List<CfSubmission> recentStatus(int count) {
        return unwrap("problemset.recentStatus", call(
                uri -> uri.path("/problemset.recentStatus").queryParam("count", count).build(),
                new ParameterizedTypeReference<>() {}));
    }

    /** The full problem set (about 11k problems). Heavy: cache the result, don't call per request. */
    public CfProblemset problemset() {
        return unwrap("problemset.problems", call(
                uri -> uri.path("/problemset.problems").build(),
                new ParameterizedTypeReference<>() {}));
    }

    private <T> CfResponse<T> call(Function<org.springframework.web.util.UriBuilder, java.net.URI> uri,
                                   ParameterizedTypeReference<CfResponse<T>> type) {
        try {
            limiter.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CodeforcesException("Interrupted while waiting for Codeforces rate limit", e);
        }
        try {
            CfResponse<T> res = http.get().uri(uri)
                    .retrieve()
                    // Codeforces answers "not found" and bad parameters with 400 plus a FAILED body.
                    .onStatus(HttpStatusCode::is4xxClientError, (req, r) -> {})
                    .body(type);
            if (res == null) {
                throw new CodeforcesException("Empty response from Codeforces");
            }
            return res;
        } catch (RestClientException e) {
            throw new CodeforcesException("Codeforces API unavailable", e);
        }
    }

    private static <T> T unwrap(String method, CfResponse<T> res) {
        if (!res.ok()) {
            throw new CodeforcesException(method + " failed: " + res.comment());
        }
        return res.result();
    }
}
