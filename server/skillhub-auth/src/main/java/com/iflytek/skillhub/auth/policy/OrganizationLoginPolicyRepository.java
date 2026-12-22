package com.iflytek.skillhub.auth.policy;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrganizationLoginPolicyRepository extends JpaRepository<OrganizationLoginPolicy, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select policy from OrganizationLoginPolicy policy where policy.organizationId = :organizationId")
    Optional<OrganizationLoginPolicy> lockByOrganizationId(@Param("organizationId") String organizationId);
}
