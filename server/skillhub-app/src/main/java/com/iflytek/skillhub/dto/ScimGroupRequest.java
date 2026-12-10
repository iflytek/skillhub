package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** Describes Group request bodies in OpenAPI. Incoming bodies are read with a byte limit. */
public record ScimGroupRequest(
        List<String> schemas,
        String externalId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String displayName,
        List<Member> members
) {
    @Schema(name = "ScimGroupMemberRequest")
    public record Member(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String value,
            String type,
            @JsonProperty("$ref") String ref
    ) {}

    @Schema(name = "ScimGroupPatchRequest")
    public record Patch(
            List<String> schemas,
            @JsonProperty("Operations") @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<PatchOperation> operations
    ) {}

    @Schema(name = "ScimGroupPatchOperation")
    public record PatchOperation(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = {"add", "replace", "remove"}) String op,
            String path,
            @Schema(implementation = PatchFields.class) Object value
    ) {}

    @Schema(name = "ScimGroupPatchFields")
    public record PatchFields(String displayName, String externalId, List<Member> members) {}
}
