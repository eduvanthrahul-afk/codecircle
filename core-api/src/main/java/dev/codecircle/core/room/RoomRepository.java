package dev.codecircle.core.room;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RoomRepository extends JpaRepository<Room, UUID> {

    Optional<Room> findByCode(String code);

    /**
     * Row lock for join/leave/start, so that e.g. two people joining the last free
     * seat at the same moment can't both get in.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Room r where r.code = :code")
    Optional<Room> lockByCode(String code);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Room r where r.id = :id")
    Optional<Room> lockById(UUID id);

    boolean existsByCode(String code);

    /** Uses ix_rooms_status_ends. */
    List<Room> findByStatusAndEndsAtBefore(Room.Status status, Instant cutoff);
}
