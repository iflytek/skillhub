package com.iflytek.skillhub.domain.authoring;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * One file entry captured inside a historical {@link DraftRevision} snapshot.
 * Reuses the immutable content-addressed {@code storageKey} stored for the draft.
 */
@Entity
@Table(name = "draft_revision_file",
        uniqueConstraints = @jakarta.persistence.UniqueConstraint(
                name = "uq_draft_revision_file", columnNames = {"draft_id", "revision", "file_path"}))
public class DraftRevisionFile {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "draft_id", nullable = false)
    private Long draftId;

    @Column(nullable = false)
    private Integer revision;

    @Column(name = "file_path", nullable = false, length = 512)
    private String filePath;

    @Column(nullable = false, length = 64)
    private String sha256;

    @Column(nullable = false)
    private Long size;

    @Column(name = "content_type", length = 128)
    private String contentType;

    @Column(name = "storage_key", nullable = false, length = 768)
    private String storageKey;

    protected DraftRevisionFile() {
    }

    public DraftRevisionFile(Long draftId, Integer revision, String filePath,
                             String sha256, Long size, String contentType, String storageKey) {
        this.draftId = draftId;
        this.revision = revision;
        this.filePath = filePath;
        this.sha256 = sha256;
        this.size = size;
        this.contentType = contentType;
        this.storageKey = storageKey;
    }

    public static DraftRevisionFile fromDraftFile(Integer revision, DraftFile file) {
        return new DraftRevisionFile(
                file.getDraftId(), revision, file.getFilePath(),
                file.getSha256(), file.getSize(), file.getContentType(), file.getStorageKey());
    }

    public Long getId() {
        return id;
    }

    public Long getDraftId() {
        return draftId;
    }

    public Integer getRevision() {
        return revision;
    }

    public String getFilePath() {
        return filePath;
    }

    public String getSha256() {
        return sha256;
    }

    public Long getSize() {
        return size;
    }

    public String getContentType() {
        return contentType;
    }

    public String getStorageKey() {
        return storageKey;
    }
}
