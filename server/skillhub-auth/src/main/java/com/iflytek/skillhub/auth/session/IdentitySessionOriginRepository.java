package com.iflytek.skillhub.auth.session;

import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface IdentitySessionOriginRepository extends JpaRepository<IdentitySessionOrigin, String> {
    Optional<IdentitySessionOrigin> findBySessionKeyHash(String sessionKeyHash);

    @Modifying
    @Query("""
            update IdentitySessionOrigin o
            set o.revokedAt = :now, o.updatedAt = :now, o.version = o.version + 1
            where o.organizationId = :organizationId and o.loginConnectionId = :connectionId and o.revokedAt is null
            """)
    void revokeForConnection(@Param("organizationId") String organizationId, @Param("connectionId") String connectionId,
                             @Param("now") Instant now);
}
