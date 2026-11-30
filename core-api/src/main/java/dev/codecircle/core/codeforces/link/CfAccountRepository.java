package dev.codecircle.core.codeforces.link;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;
import java.util.UUID;

public interface CfAccountRepository extends JpaRepository<CfAccount, UUID> {

    @Query("select count(a) > 0 from CfAccount a where lower(a.handle) = lower(:handle)")
    boolean handleLinked(String handle);

    @Query("select a from CfAccount a where lower(a.handle) = lower(:handle)")
    Optional<CfAccount> findByHandle(String handle);
}
