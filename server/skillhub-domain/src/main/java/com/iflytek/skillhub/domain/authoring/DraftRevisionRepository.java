package com.iflytek.skillhub.domain.authoring;

import java.util.List;
import java.util.Optional;

/** Domain repository contract for persisted draft revision snapshots. */
public interface DraftRevisionRepository {

    DraftRevision save(DraftRevision revision);

    List<DraftRevision> findByDraftIdOrderByRevisionDesc(Long draftId);

    Optional<DraftRevision> findByDraftIdAndRevision(Long draftId, Integer revision);
}
