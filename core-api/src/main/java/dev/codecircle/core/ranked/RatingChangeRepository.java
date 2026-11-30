package dev.codecircle.core.ranked;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface RatingChangeRepository extends JpaRepository<RatingChange, RatingChange.Key> {

    boolean existsByKeyRoomId(UUID roomId);

    List<RatingChange> findByKeyUserIdOrderByCreatedAtDesc(UUID userId, Limit limit);
}
