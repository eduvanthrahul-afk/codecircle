package dev.codecircle.core.codeforces;

import java.util.List;

/** Shapes of the Codeforces API responses we use. Unknown fields are ignored. */
public final class CfModels {

    private CfModels() {}

    /** Every Codeforces API response: status "OK" with a result, or "FAILED" with a comment. */
    public record CfResponse<T>(String status, String comment, T result) {
        public boolean ok() { return "OK".equals(status); }
    }

    public record CfUser(String handle, Integer rating, Integer maxRating, String rank) {}

    public record CfProblem(Integer contestId, String index, String name, Integer rating, List<String> tags) {
        public String key() { return contestId + index; }
    }

    public record CfProblemStatistics(Integer contestId, String index, Integer solvedCount) {}

    public record CfProblemset(List<CfProblem> problems, List<CfProblemStatistics> problemStatistics) {}

    public record CfMember(String handle) {}

    public record CfAuthor(List<CfMember> members) {}

    public record CfSubmission(long id, Integer contestId, long creationTimeSeconds, CfProblem problem,
                               CfAuthor author, String verdict, Integer passedTestCount) {

        public boolean isBy(String handle) {
            return author != null && author.members() != null
                    && author.members().stream().anyMatch(m -> m.handle().equalsIgnoreCase(handle));
        }
    }
}
