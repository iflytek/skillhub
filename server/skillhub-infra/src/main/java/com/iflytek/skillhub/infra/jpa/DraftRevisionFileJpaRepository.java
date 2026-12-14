package com.iflytek.skillhub.infra.jpa;

import com.iflytek.skillhub.domain.authoring.DraftRevisionFile;
import com.iflytek.skillhub.domain.authoring.DraftRevisionFileRepository;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** JPA-backed repository for files captured in draft revision snapshots. */
@Repository
public interface DraftRevisionFileJpaRepository
        extends JpaRepository<DraftRevisionFile, Long>, DraftRevisionFileRepository {

    List<DraftRevisionFile> findByDraftIdAndRevisionOrderByFilePath(Long draftId, Integer revision);

    Optional<DraftRevisionFile> findByDraftIdAndRevisionAndFilePath(Long draftId, Integer revision, String filePath);

    @Query("SELECT DISTINCT f.storageKey FROM DraftRevisionFile f WHERE f.draftId = :draftId")
    List<String> findDistinctStorageKeysByDraftId(@Param("draftId") Long draftId);
}
