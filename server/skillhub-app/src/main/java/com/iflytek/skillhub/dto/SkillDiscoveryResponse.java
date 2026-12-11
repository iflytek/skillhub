package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(requiredProperties = "items")
public record SkillDiscoveryResponse(List<Item> items,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "Present while candidates remain, even when the current page is empty") String nextCursor) {
    @Schema(name = "SkillDiscoveryItem", requiredProperties = {"namespace", "slug", "latestVersion", "displayName",
            "summary", "source", "rank", "matchType", "fitReason"})
    public record Item(String namespace, String slug, String latestVersion, String displayName,
                       String summary, String source, int rank,
                       @Schema(allowableValues = {"exact", "lexical", "semantic", "hybrid"}) String matchType,
                       String fitReason) {}
}
