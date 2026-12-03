package com.iflytek.skillhub.infra.jpa;

import com.iflytek.skillhub.domain.skill.conversion.SkillConversionItemStatus;
import com.iflytek.skillhub.domain.skill.conversion.SkillConversionResponsibility;
import com.iflytek.skillhub.domain.skill.conversion.SkillConversionRestriction;
import com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversion;
import com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionItem;
import com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionRepository;
import org.springframework.context.annotation.Primary;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
@Primary
public class JpaSkillOwnershipConversionRepositoryAdapter implements SkillOwnershipConversionRepository {

    private final SkillOwnershipConversionJpaRepository events;
    private final SkillOwnershipConversionItemJpaRepository items;

    public JpaSkillOwnershipConversionRepositoryAdapter(SkillOwnershipConversionJpaRepository events,
                                                        SkillOwnershipConversionItemJpaRepository items) {
        this.events = events;
        this.items = items;
    }

    @Override
    public SkillOwnershipConversion save(SkillOwnershipConversion conversion) {
        return events.save(conversion);
    }

    @Override
    public Optional<SkillOwnershipConversion> findById(Long id) {
        return events.findEventById(id);
    }

    @Override
    public Optional<SkillOwnershipConversion> findPendingByNamespaceAndRemovedUser(
            Long namespaceId, String removedUserId
    ) {
        return events.findPendingByNamespaceAndRemovedUser(
                namespaceId, removedUserId, Pageable.ofSize(1)).stream().findFirst();
    }

    @Override
    public int registerItems(Long conversionId, Long namespaceId, String removedUserId) {
        return events.insertOwnedItems(conversionId, namespaceId, removedUserId)
                + events.insertMaintainerItems(conversionId, namespaceId, removedUserId);
    }

    @Override
    public Optional<SkillOwnershipConversionItem> findItemById(Long id) {
        return items.findItemById(id);
    }

    @Override
    public List<SkillOwnershipConversionItem> findProcessableItems(int limit) {
        return items.findProcessable(Pageable.ofSize(limit));
    }

    @Override
    public List<SkillOwnershipConversionItem> findItemsByConversionId(Long conversionId) {
        return items.findByConversionIdOrderByIdAsc(conversionId);
    }

    @Override
    public Page<SkillOwnershipConversion> findUnfinishedByNamespace(Long namespaceId, Pageable pageable) {
        List<SkillOwnershipConversion> rows = events.findUnfinishedByNamespace(namespaceId, pageable);
        return new PageImpl<>(rows, pageable, rows.size());
    }

    @Override
    public SkillOwnershipConversionItem saveItem(SkillOwnershipConversionItem item) {
        return items.save(item);
    }

    @Override
    public long countPendingItems(Long conversionId) {
        return items.countByConversionIdAndStatus(conversionId, SkillConversionItemStatus.PENDING);
    }

    @Override
    public Optional<SkillConversionRestriction> findPendingRestriction(Long skillId,
                                                                       String userId,
                                                                       SkillConversionResponsibility responsibility) {
        return items.findPendingBySkillId(skillId).stream()
                .filter(item -> item.getResponsibility() == responsibility)
                .map(item -> new SkillConversionRestriction(
                        item.getSkillId(), userId, responsibility, item.getOwnershipRevision()))
                .findFirst();
    }
}
