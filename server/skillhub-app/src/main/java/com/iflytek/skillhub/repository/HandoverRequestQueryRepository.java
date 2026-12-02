package com.iflytek.skillhub.repository;

import com.iflytek.skillhub.domain.skill.handover.SkillHandoverRequest;
import com.iflytek.skillhub.dto.handover.HandoverRequestItemResponse;
import org.springframework.data.domain.Page;

/** App query-side repository that joins handover requests with the Skill and participant facts a viewer needs. */
public interface HandoverRequestQueryRepository {

    Page<HandoverRequestItemResponse> toItems(Page<SkillHandoverRequest> requests, String viewerId);

    /** One request mapped for a viewer; {@code null} when the viewer may not see it. */
    HandoverRequestItemResponse toItem(SkillHandoverRequest request, String viewerId);
}
