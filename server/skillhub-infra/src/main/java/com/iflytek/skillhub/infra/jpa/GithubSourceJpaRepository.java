package com.iflytek.skillhub.infra.jpa;

import com.iflytek.skillhub.githubsync.GithubSourceBinding;
import com.iflytek.skillhub.githubsync.GithubSourceRepository;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface GithubSourceJpaRepository extends JpaRepository<GithubSourceBinding, Long>, GithubSourceRepository {
    @Override
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM GithubSourceBinding s WHERE s.id = :id")
    Optional<GithubSourceBinding> findLockedById(@Param("id") Long id);
}
