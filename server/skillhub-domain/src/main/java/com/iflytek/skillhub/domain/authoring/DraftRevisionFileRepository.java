package com.iflytek.skillhub.domain.authoring;

import java.util.List;
import java.util.Optional;

/** Domain repository contract for files belonging to persisted draft revision snapshots. */
public interface DraftRevisionFileRepository {

    DraftRevisionFile save(DraftRevisionFile file);

    List<DraftRevisionFile> findByDraftIdAndRevisionOrderByFilePath(Long draftId, Integer revision);

    Optional<DraftRevisionFile> findByDraftIdAndRevisionAndFilePath(Long draftId, Integer revision, String filePath);

    List<String> findDistinctStorageKeysByDraftId(Long draftId);
}
