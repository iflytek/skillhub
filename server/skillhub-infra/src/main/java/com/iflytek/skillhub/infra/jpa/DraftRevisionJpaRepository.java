package com.iflytek.skillhub.infra.jpa;

import com.iflytek.skillhub.domain.authoring.DraftRevision;
import com.iflytek.skillhub.domain.authoring.DraftRevisionRepository;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/** JPA-backed repository for persisted draft revision metadata. */
@Repository
public interface DraftRevisionJpaRepository extends JpaRepository<DraftRevision, Long>, DraftRevisionRepository {

    List<DraftRevision> findByDraftIdOrderByRevisionDesc(Long draftId);

    Optional<DraftRevision> findByDraftIdAndRevision(Long draftId, Integer revision);
}
