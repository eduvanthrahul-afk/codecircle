package dev.codecircle.core.battle;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface RoomSubmissionRepository extends JpaRepository<RoomSubmission, Long> {

    List<RoomSubmission> findByRoomIdOrderBySubmittedAt(UUID roomId);
}
