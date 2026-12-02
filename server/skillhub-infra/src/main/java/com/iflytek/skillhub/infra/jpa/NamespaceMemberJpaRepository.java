package com.iflytek.skillhub.infra.jpa;

import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * JPA-backed repository for namespace membership records and paged member listings.
 */
@Repository
public interface NamespaceMemberJpaRepository
        extends JpaRepository<NamespaceMember, Long>, NamespaceMemberRepository {
    Optional<NamespaceMember> findByNamespaceIdAndUserId(Long namespaceId, String userId);
    List<NamespaceMember> findByUserId(String userId);
    Page<NamespaceMember> findByNamespaceId(Long namespaceId, Pageable pageable);

    @Query("select m from NamespaceMember m where m.namespaceId = :namespaceId "
            + "and m.userId <> :excludedUserId "
            + "and exists (select u from com.iflytek.skillhub.domain.user.UserAccount u "
            + "where u.id = m.userId and u.status = com.iflytek.skillhub.domain.user.UserStatus.ACTIVE "
            + "and u.systemAccount = false)")
    Page<NamespaceMember> searchEligibleMembers(@Param("namespaceId") Long namespaceId,
                                                @Param("excludedUserId") String excludedUserId,
                                                Pageable pageable);

    @Query("select m from NamespaceMember m where m.namespaceId = :namespaceId "
            + "and m.userId <> :excludedUserId "
            + "and exists (select u from com.iflytek.skillhub.domain.user.UserAccount u "
            + "where u.id = m.userId and u.status = com.iflytek.skillhub.domain.user.UserStatus.ACTIVE "
            + "and u.systemAccount = false "
            + "and lower(u.displayName) like concat('%', lower(:keyword), '%'))")
    Page<NamespaceMember> searchEligibleMembersByKeyword(@Param("namespaceId") Long namespaceId,
                                                         @Param("keyword") String keyword,
                                                         @Param("excludedUserId") String excludedUserId,
                                                         Pageable pageable);
    List<NamespaceMember> findByNamespaceIdAndRoleIn(Long namespaceId, Collection<NamespaceRole> roles);
    List<NamespaceMember> findByNamespaceIdAndUserIdIn(Long namespaceId, Collection<String> userIds);
    void deleteByNamespaceId(Long namespaceId);
    void deleteByNamespaceIdAndUserId(Long namespaceId, String userId);
}
