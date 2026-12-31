package dev.codecircle.core.room;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.UUID;

public interface RoomMemberRepository extends JpaRepository<RoomMember, RoomMember.Key> {

    List<RoomMember> findByKeyRoomIdOrderByJoinedAt(UUID roomId);

    /** Members in join order with their usernames and Codeforces handles, in one query. */
    @Query("""
            select new dev.codecircle.core.room.MemberRow(u.id, u.username, a.handle)
            from RoomMember m
            join User u on u.id = m.key.userId
            left join CfAccount a on a.userId = m.key.userId
            where m.key.roomId = :roomId
            order by m.joinedAt""")
    List<MemberRow> findRows(UUID roomId);

    long countByKeyRoomId(UUID roomId);
}
