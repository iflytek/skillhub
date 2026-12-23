package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.policy.OrganizationSetupScope;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.DirectoryConnectionResponse;
import com.iflytek.skillhub.dto.EnterpriseSetupContextResponse;
import com.iflytek.skillhub.dto.EnterpriseSetupRedeemRequest;
import com.iflytek.skillhub.dto.LoginConnectionCreateRequest;
import com.iflytek.skillhub.dto.LoginConnectionResponse;
import com.iflytek.skillhub.dto.LoginConnectionRevisionCreateRequest;
import com.iflytek.skillhub.dto.LoginConnectionSecretRequest;
import com.iflytek.skillhub.dto.LoginConnectionTestResponse;
import com.iflytek.skillhub.dto.OidcMetadataDiscoveryRequest;
import com.iflytek.skillhub.dto.OidcMetadataDiscoveryResponse;
import com.iflytek.skillhub.dto.OrganizationDomainChallengeResponse;
import com.iflytek.skillhub.dto.OrganizationDomainCreateRequest;
import com.iflytek.skillhub.dto.OrganizationDomainDiscoveryRequest;
import com.iflytek.skillhub.dto.OrganizationDomainReissueRequest;
import com.iflytek.skillhub.dto.OrganizationDomainResponse;
import com.iflytek.skillhub.ratelimit.RateLimit;
import com.iflytek.skillhub.service.DirectoryConnectionAppService;
import com.iflytek.skillhub.service.EnterpriseConnectionAppService;
import com.iflytek.skillhub.service.OrganizationDomainAppService;
import com.iflytek.skillhub.service.OrganizationSetupLinkAppService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Temporary scoped workspace for an enterprise IT administrator using a setup link. */
@RestController
@RequestMapping("/api/v1/enterprise-setup")
public class EnterpriseSetupController extends BaseApiController {
    private final OrganizationSetupLinkAppService links;
    private final OrganizationDomainAppService domains;
    private final EnterpriseConnectionAppService connections;
    private final DirectoryConnectionAppService directory;

    public EnterpriseSetupController(ApiResponseFactory responses, OrganizationSetupLinkAppService links,
                                     OrganizationDomainAppService domains,
                                     EnterpriseConnectionAppService connections,
                                     DirectoryConnectionAppService directory) {
        super(responses);
        this.links = links;
        this.domains = domains;
        this.connections = connections;
        this.directory = directory;
    }

    @PostMapping("/redeem")
    @RateLimit(category = "enterprise-setup-redeem", anonymous = 10, authenticated = 10, windowSeconds = 60)
    @Operation(operationId = "redeemEnterpriseSetupLink", summary = "Redeem an enterprise setup link")
    public ApiResponse<EnterpriseSetupContextResponse> redeem(
            @Valid @RequestBody EnterpriseSetupRedeemRequest request,
            HttpServletRequest httpRequest
    ) {
        var setup = links.redeem(request.token());
        HttpSession session = httpRequest.getSession(true);
        links.bindSession(session, setup);
        return ok("response.success.updated", links.context(setup));
    }

    @GetMapping("/context")
    @Operation(operationId = "getEnterpriseSetupContext", summary = "Read the redeemed enterprise setup workspace")
    public ApiResponse<EnterpriseSetupContextResponse> context(HttpServletRequest httpRequest) {
        var setup = links.requireSession(httpRequest.getSession(false));
        return ok("response.success.read", links.context(setup));
    }

    @PostMapping("/logout")
    @Operation(operationId = "closeEnterpriseSetupSession", summary = "Close the temporary enterprise setup session")
    public ApiResponse<Void> logout(HttpServletRequest httpRequest) {
        links.clearSession(httpRequest.getSession(false));
        return ok("response.success.updated", null);
    }

    @GetMapping("/domains")
    @Operation(operationId = "listEnterpriseSetupDomains", summary = "List domains in the setup workspace")
    public ApiResponse<List<OrganizationDomainResponse>> listDomains(HttpServletRequest httpRequest) {
        var setup = session(httpRequest);
        links.requireScope(setup, OrganizationSetupScope.DOMAINS);
        return ok("response.success.read",
                links.runScoped(setup, () -> domains.list(setup.organizationId(), setup.actorId())));
    }

    @PostMapping("/domains")
    @Operation(operationId = "createEnterpriseSetupDomain", summary = "Claim a domain in the setup workspace")
    public ApiResponse<OrganizationDomainChallengeResponse> createDomain(
            @RequestBody OrganizationDomainCreateRequest request, HttpServletRequest httpRequest) {
        var setup = session(httpRequest);
        links.requireScope(setup, OrganizationSetupScope.DOMAINS);
        return ok("response.success.created", links.runScoped(setup,
                () -> domains.create(setup.organizationId(), request.domain(), setup.actorId())));
    }

    @PostMapping("/domains/{domainId}/reissue")
    @Operation(operationId = "reissueEnterpriseSetupDomain", summary = "Reissue a domain challenge in the setup workspace")
    public ApiResponse<OrganizationDomainChallengeResponse> reissueDomain(
            @PathVariable String domainId, @Valid @RequestBody OrganizationDomainReissueRequest request,
            HttpServletRequest httpRequest) {
        var setup = session(httpRequest);
        links.requireScope(setup, OrganizationSetupScope.DOMAINS);
        return ok("response.success.updated", links.runScoped(setup,
                () -> domains.reissue(setup.organizationId(), domainId, request.version(), setup.actorId())));
    }

    @PostMapping("/domains/{domainId}/verify")
    @RateLimit(category = "enterprise-setup-domain-verify", anonymous = 10, authenticated = 10, windowSeconds = 60)
    @Operation(operationId = "verifyEnterpriseSetupDomain", summary = "Verify a domain in the setup workspace")
    public ApiResponse<OrganizationDomainResponse> verifyDomain(
            @PathVariable String domainId, HttpServletRequest httpRequest) {
        var setup = session(httpRequest);
        links.requireScope(setup, OrganizationSetupScope.DOMAINS);
        return ok("response.success.updated", links.runScoped(setup,
                () -> domains.verify(setup.organizationId(), domainId, setup.actorId())));
    }

    @PutMapping("/domains/{domainId}/discovery")
    @Operation(operationId = "setEnterpriseSetupDomainDiscovery", summary = "Set domain discovery in the setup workspace")
    public ApiResponse<OrganizationDomainResponse> setDiscovery(
            @PathVariable String domainId, @Valid @RequestBody OrganizationDomainDiscoveryRequest request,
            HttpServletRequest httpRequest) {
        var setup = session(httpRequest);
        links.requireScope(setup, OrganizationSetupScope.DOMAINS);
        return ok("response.success.updated", links.runScoped(setup,
                () -> domains.setDiscovery(setup.organizationId(), domainId, request.enabled(), setup.actorId())));
    }

    @PostMapping("/connections/oidc/metadata")
    @RateLimit(category = "enterprise-setup-oidc-metadata", anonymous = 10, authenticated = 10, windowSeconds = 60)
    @Operation(operationId = "discoverEnterpriseSetupOidcMetadata", summary = "Import OIDC metadata in the setup workspace")
    public ApiResponse<OidcMetadataDiscoveryResponse> discoverOidcMetadata(
            @Valid @RequestBody OidcMetadataDiscoveryRequest request, HttpServletRequest httpRequest) {
        var setup = session(httpRequest);
        links.requireScope(setup, OrganizationSetupScope.LOGIN);
        return ok("response.success.read", connections.discoverOidcMetadata(request.metadataUrl()));
    }

    @PostMapping("/connections/oidc")
    @Operation(operationId = "createEnterpriseSetupOidcConnection", summary = "Create an OIDC connection draft")
    public ApiResponse<LoginConnectionResponse> createOidcConnection(
            @Valid @RequestBody LoginConnectionCreateRequest request, HttpServletRequest httpRequest) {
        var setup = session(httpRequest);
        links.requireScope(setup, OrganizationSetupScope.LOGIN);
        return ok("response.success.created", links.runScoped(setup,
                () -> connections.create(setup.organizationId(), request, setup.actorId())));
    }

    @PostMapping("/connections/{connectionId}/revisions")
    @Operation(operationId = "createEnterpriseSetupOidcRevision", summary = "Create an OIDC connection draft revision")
    public ApiResponse<LoginConnectionResponse> createOidcRevision(
            @PathVariable String connectionId, @Valid @RequestBody LoginConnectionRevisionCreateRequest request,
            HttpServletRequest httpRequest) {
        var setup = session(httpRequest);
        links.requireScope(setup, OrganizationSetupScope.LOGIN);
        return ok("response.success.created", links.runScoped(setup,
                () -> connections.createRevision(setup.organizationId(), connectionId, request, setup.actorId())));
    }

    @PostMapping("/connections/{connectionId}/revisions/{revisionId}/test")
    @RateLimit(category = "enterprise-setup-connection-test", anonymous = 30, authenticated = 30, windowSeconds = 60)
    @Operation(operationId = "testEnterpriseSetupOidcRevision", summary = "Probe an OIDC connection revision")
    public ApiResponse<LoginConnectionTestResponse> testOidcRevision(
            @PathVariable String connectionId, @PathVariable String revisionId, HttpServletRequest httpRequest) {
        var setup = session(httpRequest);
        links.requireScope(setup, OrganizationSetupScope.LOGIN);
        return ok("response.success.updated", links.runScoped(setup,
                () -> connections.testRevision(setup.organizationId(), connectionId, revisionId, setup.actorId())));
    }

    @PostMapping("/connections/{connectionId}/revisions/{revisionId}/secret")
    @RateLimit(category = "enterprise-setup-connection-secret", anonymous = 20, authenticated = 20, windowSeconds = 60)
    @Operation(operationId = "writeEnterpriseSetupOidcSecret", summary = "Store a write-only OIDC client secret")
    public ApiResponse<LoginConnectionResponse> writeOidcSecret(
            @PathVariable String connectionId, @PathVariable String revisionId,
            @Valid @RequestBody LoginConnectionSecretRequest request, HttpServletRequest httpRequest) {
        var setup = session(httpRequest);
        links.requireScope(setup, OrganizationSetupScope.LOGIN_SECRETS);
        return ok("response.success.updated", links.runScoped(setup, () -> connections.writeSecret(
                setup.organizationId(), connectionId, revisionId, request, setup.actorId())));
    }

    @GetMapping("/directory-connections")
    @Operation(operationId = "listEnterpriseSetupDirectoryConnections",
            summary = "List directory sources in the setup workspace")
    public ApiResponse<List<DirectoryConnectionResponse>> listDirectory(HttpServletRequest httpRequest) {
        var setup = session(httpRequest);
        links.requireScope(setup, OrganizationSetupScope.DIRECTORY);
        return ok("response.success.read",
                links.runScoped(setup, () -> directory.list(setup.organizationId(), setup.actorId())));
    }

    @PostMapping("/directory-connections")
    @Operation(operationId = "createEnterpriseSetupDirectoryDraft",
            summary = "Create a SCIM directory draft without exposing bootstrap secret")
    public ApiResponse<DirectoryConnectionResponse> createDirectoryDraft(HttpServletRequest httpRequest) {
        var setup = session(httpRequest);
        links.requireScope(setup, OrganizationSetupScope.DIRECTORY);
        return ok("response.success.created", links.runScoped(setup,
                () -> directory.create(setup.organizationId(), setup.actorId()).withoutSecret()));
    }

    private OrganizationSetupLinkAppService.SetupSession session(HttpServletRequest request) {
        return links.requireSession(request.getSession(false));
    }
}
