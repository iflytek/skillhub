package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ScimGroupResource(
        List<String> schemas,
        String id,
        String externalId,
        String displayName,
        List<Member> members,
        ScimUserResource.ScimMeta meta
) {
    public static final String SCHEMA = "urn:ietf:params:scim:schemas:core:2.0:Group";

    @Schema(name = "ScimGroupMember")
    public record Member(String value, String type) {}

    @Schema(name = "ScimGroupListResponse")
    public record Page(
            List<String> schemas,
            long totalResults,
            int startIndex,
            int itemsPerPage,
            @JsonProperty("Resources") List<ScimGroupResource> resources
    ) {}
}
