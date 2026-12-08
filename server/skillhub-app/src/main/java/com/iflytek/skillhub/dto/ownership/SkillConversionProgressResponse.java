package com.iflytek.skillhub.dto.ownership;

import com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversion;
import com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionItem;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

/**
 * Progress of one removal event (REQ-DEP-06, REQ-DEP-09).
 *
 * <p>{@code pending} is what still restricts the recorded responsibilities; the namespace screen
 * shows it so an operator can see that conversion has not finished yet.
 */
public record SkillConversionProgressResponse(
        Long conversionId,
        String removedUserId,
        String operatorId,
        String reason,
        String status,
        Instant createdAt,
        long pendingItems,
        List<Item> items) {

    @Schema(name = "SkillConversionProgressItem")
    public record Item(
            Long itemId,
            Long skillId,
            String responsibility,
            String status,
            int recordedRevision,
            String failureReason,
            Instant processedAt) {

        public static Item from(SkillOwnershipConversionItem item) {
            return new Item(item.getId(), item.getSkillId(), item.getResponsibility().name(),
                    item.getStatus().name(), item.getOwnershipRevision(), item.getFailureReason(),
                    item.getProcessedAt());
        }
    }

    public static SkillConversionProgressResponse from(SkillOwnershipConversion conversion,
                                                       List<SkillOwnershipConversionItem> items,
                                                       long pendingItems) {
        return new SkillConversionProgressResponse(
                conversion.getId(),
                conversion.getRemovedUserId(),
                conversion.getOperatorId(),
                conversion.getReason(),
                conversion.getStatus().name(),
                conversion.getCreatedAt(),
                pendingItems,
                items.stream().map(Item::from).toList());
    }
}
