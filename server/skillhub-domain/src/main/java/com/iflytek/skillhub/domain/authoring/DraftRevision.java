package com.iflytek.skillhub.domain.authoring;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Clock;
import java.time.Instant;

/**
 * Immutable metadata record for one historical revision of a {@link SkillDraft}.
 * Its file manifest lives in {@link DraftRevisionFile} rows sharing {@code (draftId, revision)}.
 */
@Entity
@Table(name = "draft_revision",
        uniqueConstraints = @jakarta.persistence.UniqueConstraint(
                name = "uq_draft_revision", columnNames = {"draft_id", "revision"}))
public class DraftRevision {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "draft_id", nullable = false)
    private Long draftId;

    @Column(nullable = false)
    private Integer revision;

    @Column(name = "content_digest", nullable = false, length = 64)
    private String contentDigest;

    @Column(name = "file_count", nullable = false)
    private Integer fileCount;

    @Column(name = "total_size", nullable = false)
    private Long totalSize;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private DraftRevisionSource source;

    @Column(name = "restored_from_revision")
    private Integer restoredFromRevision;

    @Column(name = "created_by", nullable = false, length = 128)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected DraftRevision() {
    }

    public DraftRevision(Long draftId, Integer revision, String contentDigest,
                         int fileCount, long totalSize, DraftRevisionSource source,
                         Integer restoredFromRevision, String createdBy) {
        if (revision == null || revision < 1) {
            throw new IllegalArgumentException("Draft revision must be positive");
        }
        if (fileCount < 0 || totalSize < 0) {
            throw new IllegalArgumentException("Draft revision counts must be nonnegative");
        }
        this.draftId = draftId;
        this.revision = revision;
        this.contentDigest = contentDigest;
        this.fileCount = fileCount;
        this.totalSize = totalSize;
        this.source = source;
        this.restoredFromRevision = restoredFromRevision;
        this.createdBy = createdBy;
    }

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now(Clock.systemUTC());
        }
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

    public String getContentDigest() {
        return contentDigest;
    }

    public Integer getFileCount() {
        return fileCount;
    }

    public Long getTotalSize() {
        return totalSize;
    }

    public DraftRevisionSource getSource() {
        return source;
    }

    public Integer getRestoredFromRevision() {
        return restoredFromRevision;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
