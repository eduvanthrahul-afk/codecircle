package dev.codecircle.core.room;

import dev.codecircle.core.room.ProblemPicker.Picked;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/** The problems of each battle, in order (position 0 is the easiest). */
@Component
public class RoomProblems {

    private final JdbcTemplate jdbc;

    public RoomProblems(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void save(UUID roomId, List<Picked> problems) {
        for (int i = 0; i < problems.size(); i++) {
            Picked p = problems.get(i);
            jdbc.update("""
                    insert into room_problems (room_id, position, contest_id, problem_index, name, rating)
                    values (?, ?, ?, ?, ?, ?)""", roomId, i, p.contestId(), p.index(), p.name(), p.rating());
        }
    }

    public List<Picked> of(UUID roomId) {
        return jdbc.query("""
                        select contest_id, problem_index, name, rating from room_problems
                        where room_id = ? order by position""",
                (rs, i) -> new Picked(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getInt(4)), roomId);
    }
}
