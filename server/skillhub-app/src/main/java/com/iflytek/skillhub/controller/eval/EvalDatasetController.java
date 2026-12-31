package com.iflytek.skillhub.controller.eval;

import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.domain.eval.EvalDataset;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.CreateCustomEvalDatasetRequest;
import com.iflytek.skillhub.dto.EvalDatasetResponse;
import com.iflytek.skillhub.dto.EvalDatasetSnapshotResponse;
import com.iflytek.skillhub.dto.GenerateAutoEvalDatasetRequest;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.ratelimit.RateLimit;
import com.iflytek.skillhub.service.eval.EvalDatasetAppService;
import com.iflytek.skillhub.service.eval.EvalDatasetAppService.AuditContext;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Dual-prefix REST endpoints ({@code /api/v1/eval/datasets} and {@code /api/web/eval/datasets})
 * for importing {@code custom} ({@code USER_PROVIDED}) datasets, generating {@code auto}
 * ({@code MODEL_GENERATED}) datasets, and inspecting frozen snapshots.
 */
@RestController
@RequestMapping({"/api/v1/eval/datasets", "/api/web/eval/datasets"})
@ConditionalOnProperty(prefix = "skillhub.eval", name = "enabled", havingValue = "true", matchIfMissing = true)
public class EvalDatasetController extends BaseApiController {

    private final EvalDatasetAppService datasetAppService;
    private final RequestIdAccessor requestIdAccessor;

    public EvalDatasetController(ApiResponseFactory responseFactory,
                                 EvalDatasetAppService datasetAppService,
                                 RequestIdAccessor requestIdAccessor) {
        super(responseFactory);
        this.datasetAppService = datasetAppService;
        this.requestIdAccessor = requestIdAccessor;
    }

    @Operation(operationId = "createCustomEvalDataset",
            summary = "Import, validate, and freeze a custom evaluation dataset")
    @RateLimit(category = "eval-dataset-custom", authenticated = 30, anonymous = 0, windowSeconds = 60)
    @PostMapping("/custom")
    public ApiResponse<EvalDatasetResponse> createCustomDataset(
            @Valid @RequestBody CreateCustomEvalDatasetRequest request,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @RequestAttribute(value = "platformRoles", required = false) Set<String> platformRoles,
            HttpServletRequest httpRequest) {
        EvalDataset dataset = datasetAppService.importCustomDataset(
                request, userId, userNsRoles, platformRoles, auditContext(httpRequest));
        return ok("response.success.created", EvalDatasetResponse.from(dataset));
    }

    @Operation(operationId = "generateAutoEvalDataset",
            summary = "Generate, validate, and freeze an auto evaluation dataset from SKILL.md")
    @RateLimit(category = "eval-dataset-auto", authenticated = 6, anonymous = 0, windowSeconds = 60)
    @PostMapping("/auto")
    public ApiResponse<EvalDatasetResponse> generateAutoDataset(
            @Valid @RequestBody GenerateAutoEvalDatasetRequest request,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @RequestAttribute(value = "platformRoles", required = false) Set<String> platformRoles,
            HttpServletRequest httpRequest) {
        EvalDataset dataset = datasetAppService.generateAutoDataset(
                request, userId, userNsRoles, platformRoles, auditContext(httpRequest));
        return ok("response.success.created", EvalDatasetResponse.from(dataset));
    }

    @Operation(operationId = "listEvalDatasets",
            summary = "List evaluation datasets for a Skill")
    @RateLimit(category = "eval-dataset-read", authenticated = 120, anonymous = 0, windowSeconds = 60)
    @GetMapping
    public ApiResponse<List<EvalDatasetResponse>> listDatasets(
            @RequestParam("skillId") Long skillId,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @RequestAttribute(value = "platformRoles", required = false) Set<String> platformRoles) {
        List<EvalDatasetResponse> items = datasetAppService
                .listDatasets(skillId, userId, userNsRoles, platformRoles)
                .stream()
                .map(EvalDatasetResponse::from)
                .toList();
        return ok("response.success", items);
    }

    @Operation(operationId = "getEvalDataset",
            summary = "Get metadata of an evaluation dataset")
    @RateLimit(category = "eval-dataset-read", authenticated = 120, anonymous = 0, windowSeconds = 60)
    @GetMapping("/{datasetId}")
    public ApiResponse<EvalDatasetResponse> getDataset(
            @PathVariable Long datasetId,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @RequestAttribute(value = "platformRoles", required = false) Set<String> platformRoles) {
        return ok("response.success", EvalDatasetResponse.from(
                datasetAppService.getDataset(datasetId, userId, userNsRoles, platformRoles)));
    }

    @Operation(operationId = "getEvalDatasetSnapshot",
            summary = "Read the immutable frozen snapshot of an evaluation dataset")
    @RateLimit(category = "eval-dataset-read", authenticated = 120, anonymous = 0, windowSeconds = 60)
    @GetMapping("/{datasetId}/snapshot")
    public ApiResponse<EvalDatasetSnapshotResponse> getDatasetSnapshot(
            @PathVariable Long datasetId,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @RequestAttribute(value = "platformRoles", required = false) Set<String> platformRoles) {
        return ok("response.success",
                datasetAppService.getDatasetSnapshot(datasetId, userId, userNsRoles, platformRoles));
    }

    private AuditContext auditContext(HttpServletRequest httpRequest) {
        return new AuditContext(
                requestIdAccessor.current(),
                httpRequest.getRemoteAddr(),
                httpRequest.getHeader("User-Agent")
        );
    }
}
