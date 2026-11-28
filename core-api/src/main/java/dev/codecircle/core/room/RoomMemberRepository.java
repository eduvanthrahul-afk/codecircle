package dev.codecircle.core.room;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface RoomMemberRepository extends JpaRepository<RoomMember, RoomMember.Key> {

    List<RoomMember> findByKeyRoomIdOrderByJoinedAt(UUID roomId);

    long countByKeyRoomId(UUID roomId);
}
