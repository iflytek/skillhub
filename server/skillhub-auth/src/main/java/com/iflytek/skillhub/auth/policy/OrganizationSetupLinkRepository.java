package com.iflytek.skillhub.auth.policy;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrganizationSetupLinkRepository extends JpaRepository<OrganizationSetupLink, String> {
    Optional<OrganizationSetupLink> findByTokenHash(String tokenHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select link from OrganizationSetupLink link where link.tokenHash = :tokenHash")
    Optional<OrganizationSetupLink> lockByTokenHash(@Param("tokenHash") String tokenHash);

    List<OrganizationSetupLink> findByOrganizationIdOrderByCreatedAtDesc(String organizationId);

    Optional<OrganizationSetupLink> findByOrganizationIdAndId(String organizationId, String id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select link from OrganizationSetupLink link
            where link.organizationId = :organizationId and link.revokedAt is null
            """)
    List<OrganizationSetupLink> lockActiveByOrganizationId(@Param("organizationId") String organizationId);
}
