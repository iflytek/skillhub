package com.iflytek.skillhub.controller;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.iflytek.skillhub.config.DirectoryProvisioningProperties;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import com.iflytek.skillhub.dto.ScimErrorResponse;
import com.iflytek.skillhub.dto.ScimGroupRequest;
import com.iflytek.skillhub.dto.ScimGroupResource;
import com.iflytek.skillhub.exception.ScimProtocolException;
import com.iflytek.skillhub.service.DirectoryGroupScimAppService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(
        value = "/api/v1/organizations/{organizationId}/directory-connections/{connectionId}/scim/v2/Groups",
        produces = ScimGroupController.SCIM_JSON
)
public class ScimGroupController {

    private static final Logger LOG = LoggerFactory.getLogger(ScimGroupController.class);
    static final String SCIM_JSON = "application/scim+json";

    private final DirectoryGroupScimAppService groups;
    private final DirectoryProvisioningProperties properties;
    private final ObjectReader reader;

    public ScimGroupController(
            DirectoryGroupScimAppService groups, DirectoryProvisioningProperties properties, ObjectMapper mapper
    ) {
        this.groups = groups;
        this.properties = properties;
        reader = mapper.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    @GetMapping
    public ScimGroupResource.Page listGroups(
            @PathVariable String organizationId,
            @PathVariable String connectionId,
            @Parameter(schema = @Schema(type = "integer", defaultValue = "1"))
            @RequestParam(required = false) String startIndex,
            @Parameter(schema = @Schema(type = "integer"))
            @RequestParam(required = false) String count,
            @RequestParam(required = false) String filter,
            @RequestParam(required = false) String excludedAttributes
    ) {
        return groups.list(new Scope(organizationId, connectionId), parsePageValue(startIndex, 1),
                parsePageValue(count, properties.getMaxPageCount()), filter, excludeMembers(excludedAttributes));
    }

    @GetMapping("/{groupId}")
    public ResponseEntity<ScimGroupResource> getGroup(
            @PathVariable String organizationId, @PathVariable String connectionId, @PathVariable String groupId,
            @RequestParam(required = false) String excludedAttributes
    ) {
        return respond(groups.get(new Scope(organizationId, connectionId), groupId, excludeMembers(excludedAttributes)));
    }

    @ApiResponse(responseCode = "200", description = "Existing group returned for a replay", content = @Content(
            mediaType = SCIM_JSON, schema = @Schema(implementation = ScimGroupResource.class)))
    @ApiResponse(responseCode = "201", description = "Group created", content = @Content(
            mediaType = SCIM_JSON, schema = @Schema(implementation = ScimGroupResource.class)))
    @PostMapping(consumes = {SCIM_JSON, MediaType.APPLICATION_JSON_VALUE})
    @Operation(requestBody = @RequestBody(required = true, content = {
            @Content(mediaType = SCIM_JSON, schema = @Schema(implementation = ScimGroupRequest.class)),
            @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ScimGroupRequest.class))
    }))
    public ResponseEntity<ScimGroupResource> createGroup(
            @PathVariable String organizationId, @PathVariable String connectionId, HttpServletRequest request
    ) {
        var result = groups.create(new Scope(organizationId, connectionId), readBody(request));
        ScimGroupResource group = result.resource();
        if (!result.created()) {
            return respond(group);
        }
        return ResponseEntity.created(URI.create(group.meta().location())).eTag(group.meta().version()).body(group);
    }

    @PutMapping(value = "/{groupId}", consumes = {SCIM_JSON, MediaType.APPLICATION_JSON_VALUE})
    @Operation(requestBody = @RequestBody(required = true, content = {
            @Content(mediaType = SCIM_JSON, schema = @Schema(implementation = ScimGroupRequest.class)),
            @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ScimGroupRequest.class))
    }))
    public ResponseEntity<ScimGroupResource> replaceGroup(
            @PathVariable String organizationId, @PathVariable String connectionId, @PathVariable String groupId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch, HttpServletRequest request
    ) {
        return respond(groups.replace(new Scope(organizationId, connectionId), groupId, readBody(request), ifMatch));
    }

    @PatchMapping(value = "/{groupId}", consumes = {SCIM_JSON, MediaType.APPLICATION_JSON_VALUE})
    @Operation(requestBody = @RequestBody(required = true, content = {
            @Content(mediaType = SCIM_JSON, schema = @Schema(implementation = ScimGroupRequest.Patch.class)),
            @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = ScimGroupRequest.Patch.class))
    }))
    public ResponseEntity<ScimGroupResource> patchGroup(
            @PathVariable String organizationId, @PathVariable String connectionId, @PathVariable String groupId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch, HttpServletRequest request
    ) {
        return respond(groups.patch(new Scope(organizationId, connectionId), groupId, readBody(request), ifMatch));
    }

    @ApiResponse(responseCode = "204", description = "Group deleted")
    @DeleteMapping("/{groupId}")
    public ResponseEntity<Void> deleteGroup(
            @PathVariable String organizationId, @PathVariable String connectionId, @PathVariable String groupId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch
    ) {
        groups.delete(new Scope(organizationId, connectionId), groupId, ifMatch);
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(ScimProtocolException.class)
    public ResponseEntity<ScimErrorResponse> protocolError(ScimProtocolException ex) {
        return scimError(ex.getStatus(), ex.getScimType(), ex.getMessage());
    }

    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<ScimErrorResponse> unexpectedError(RuntimeException ex, HttpServletRequest request) {
        LOG.error("SCIM Groups request failed [method={}, exceptionType={}]",
                request.getMethod(), ex.getClass().getSimpleName());
        return scimError(HttpStatus.INTERNAL_SERVER_ERROR, null, "SCIM Groups request failed");
    }

    private ResponseEntity<ScimErrorResponse> scimError(HttpStatus status, String type, String detail) {
        return ResponseEntity.status(status).contentType(MediaType.valueOf(SCIM_JSON)).body(new ScimErrorResponse(
                List.of("urn:ietf:params:scim:api:messages:2.0:Error"),
                detail, Integer.toString(status.value()), type));
    }

    private ResponseEntity<ScimGroupResource> respond(ScimGroupResource group) {
        return ResponseEntity.ok().eTag(group.meta().version()).body(group);
    }

    private JsonNode readBody(HttpServletRequest request) {
        int limit = Math.min(properties.getMaxRequestBytes(), Integer.MAX_VALUE - 1);
        if (request.getContentLengthLong() > limit) {
            throw bodyTooLarge();
        }
        try {
            byte[] content = request.getInputStream().readNBytes(limit + 1);
            if (content.length > limit) {
                throw bodyTooLarge();
            }
            return reader.readValue(content);
        } catch (IOException ex) {
            throw new ScimProtocolException(HttpStatus.BAD_REQUEST, "invalidSyntax", "Invalid SCIM JSON request");
        }
    }

    private ScimProtocolException bodyTooLarge() {
        return new ScimProtocolException(
                HttpStatus.REQUEST_ENTITY_TOO_LARGE, "invalidValue", "SCIM request body is too large");
    }

    private int parsePageValue(String value, int defaultValue) {
        try {
            return value == null ? defaultValue : Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            throw new ScimProtocolException(HttpStatus.BAD_REQUEST, "invalidValue", "Invalid SCIM pagination");
        }
    }

    private boolean excludeMembers(String attributes) {
        return attributes != null && Arrays.stream(attributes.split(","))
                .map(String::trim).anyMatch("members"::equalsIgnoreCase);
    }
}
