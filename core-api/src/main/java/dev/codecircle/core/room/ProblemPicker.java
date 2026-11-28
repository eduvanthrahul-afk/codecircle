package dev.codecircle.core.room;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Picks a random rated problem in a range that none of the excluded keys match. */
@Component
public class ProblemPicker {

    public record Picked(int contestId, String index, String name, int rating) {
        public String key() { return contestId + index; }
        public String url() { return "https://codeforces.com/problemset/problem/" + contestId + "/" + index; }
    }

    /** Sample size per attempt; large enough that solved problems rarely exhaust it. */
    static final int SAMPLE = 50;

    private final JdbcTemplate jdbc;

    public ProblemPicker(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Picked> pick(int minRating, int maxRating, Set<String> exclude) {
        for (int attempt = 0; attempt < 3; attempt++) {
            List<Picked> sample = jdbc.query("""
                    select contest_id, problem_index, name, rating
                    from cf_problems
                    where rating between ? and ?
                    order by random()
                    limit ?""",
                    (rs, i) -> new Picked(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getInt(4)),
                    minRating, maxRating, SAMPLE);
            if (sample.isEmpty()) {
                return Optional.empty();
            }
            Optional<Picked> first = firstNotExcluded(sample, exclude);
            if (first.isPresent()) {
                return first;
            }
        }
        return Optional.empty();
    }

    static Optional<Picked> firstNotExcluded(List<Picked> candidates, Set<String> exclude) {
        return candidates.stream().filter(p -> !exclude.contains(p.key())).findFirst();
    }
}
