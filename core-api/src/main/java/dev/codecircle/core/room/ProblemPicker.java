package dev.codecircle.core.room;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Picks random rated problems in a range that none of the excluded keys match. */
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
        return pick(minRating, maxRating, List.of(), exclude, 1).stream().findFirst();
    }

    /**
     * {@code count} different problems, easiest first. Empty if the range (and tags) can't
     * supply that many unsolved problems.
     *
     * @param tags a problem matches if it has any of them; empty matches every problem
     */
    public List<Picked> pick(int minRating, int maxRating, List<String> tags, Set<String> exclude, int count) {
        String tagList = String.join(",", tags);
        Set<String> taken = new HashSet<>(exclude);
        List<Picked> chosen = new ArrayList<>();
        for (int attempt = 0; attempt < 3 && chosen.size() < count; attempt++) {
            List<Picked> sample = jdbc.query("""
                    select contest_id, problem_index, name, rating
                    from cf_problems
                    where rating between ? and ?
                      and (? = '' or tags && string_to_array(?, ','))
                    order by random()
                    limit ?""",
                    (rs, i) -> new Picked(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getInt(4)),
                    minRating, maxRating, tagList, tagList, SAMPLE);
            if (sample.isEmpty()) {
                break;
            }
            for (Picked p : notExcluded(sample, taken)) {
                if (chosen.size() == count) break;
                chosen.add(p);
                taken.add(p.key());
            }
        }
        if (chosen.size() < count) {
            return List.of();
        }
        chosen.sort(Comparator.comparingInt(Picked::rating).thenComparingInt(Picked::contestId));
        return chosen;
    }

    /** A problem by its id, rated or not. */
    public Optional<Picked> find(int contestId, String index) {
        return jdbc.query("""
                        select contest_id, problem_index, name, coalesce(rating, 0)
                        from cf_problems where contest_id = ? and problem_index = ?""",
                (rs, i) -> new Picked(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getInt(4)),
                contestId, index).stream().findFirst();
    }

    static Optional<Picked> firstNotExcluded(List<Picked> candidates, Set<String> exclude) {
        return candidates.stream().filter(p -> !exclude.contains(p.key())).findFirst();
    }

    static List<Picked> notExcluded(List<Picked> candidates, Set<String> exclude) {
        return candidates.stream().filter(p -> !exclude.contains(p.key())).toList();
    }
}
